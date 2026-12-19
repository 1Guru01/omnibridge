package app.omnibridge.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.OpenableColumns
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import javax.net.ssl.SSLException
import kotlin.random.Random

internal data class LinkState(
    val active: Boolean = false,
    val message: Int = R.string.unpaired,
    val code: String? = null,
    val pc: String? = null,
    val fileMessage: Int? = null,
    val fileName: String? = null,
)

// All mutable connection state is confined to one worker. UI and notification actions
// enter via service commands. A callback from an old socket cannot affect a new one.
class SyncService : Service() {
    companion object {
        internal val state = MutableStateFlow(LinkState())
        private const val CHANNEL = "phone-status"
        private const val PAUSE = "pause"
        private const val FORGET = "forget"
        private const val SEND_FILE = "send_file"
        private const val MAX_FILE_BYTES = 50L * 1024 * 1024

        internal fun start(context: Context, invitation: String? = null) {
            val intent = Intent(context, SyncService::class.java).putExtra("invitation", invitation)
            context.startForegroundService(intent)
        }

        internal fun stop(context: Context, forget: Boolean = false) {
            context.startService(Intent(context, SyncService::class.java)
                .setAction(if (forget) FORGET else PAUSE))
        }

        internal fun sendFile(context: Context, uri: Uri) {
            val intent = Intent(context, SyncService::class.java)
                .setAction(SEND_FILE)
                .setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startService(intent)
        }
    }

    private data class OutgoingFile(val uri: Uri, val name: String, val size: Long, val sha256: String)
    private class FileTooLargeException : Exception()

    private val thread = HandlerThread("OmniBridge status")
    private lateinit var worker: Handler
    private val store by lazy { PairingStore(this) }
    private val networks by lazy { getSystemService(ConnectivityManager::class.java) }
    private lateinit var pairing: Pairing
    private lateinit var client: OkHttpClient
    private var discovery: MdnsDiscovery? = null
    private var outgoingFile: OutgoingFile? = null
    private var transferId: String? = null
    private var fileCall: Call? = null
    private var filePreparation: Thread? = null
    private var preparingUri: Uri? = null
    private var socket: WebSocket? = null
    private var inviting = false
    private var ready = false
    private var active = false
    private var retries = 0
    private var battery = Battery()
    private var lastAck = 0L
    private val retry = Runnable { connect() }
    private val deadline = Runnable { disconnected() }
    private val heartbeat = object : Runnable {
        override fun run() {
            if (!ready) return
            if (SystemClock.elapsedRealtime() - lastAck > 30_000) {
                disconnected()
                return
            }
            publish()
            if (ready) worker.postDelayed(this, 12_000)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val next = intent.battery()
            if (battery != next) {
                battery = next
                publish()
            }
        }
    }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (active) discovery?.restart()
            if (active && !inviting && socket == null) {
                worker.removeCallbacks(retry)
                connect()
            }
        }

        override fun onLost(network: Network) {
            if (socket != null) disconnected()
        }
    }

    override fun onCreate() {
        super.onCreate()
        thread.start()
        worker = Handler(thread.looper)
        val channel = NotificationChannel(CHANNEL, getString(R.string.sync_channel),
            NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), null, worker)
        networks.registerDefaultNetworkCallback(network, worker)
    }

    override fun onBind(intent: Intent) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == SEND_FILE) {
            val uri = intent.data
            if (uri != null) worker.post { prepareFile(uri) }
            return START_NOT_STICKY
        }
        if (action == PAUSE || action == FORGET) {
            worker.post {
                finish(if (store.paired) R.string.paused else R.string.unpaired, action == FORGET)
            }
            return START_NOT_STICKY
        }
        startForeground(1, notification())
        val qr = intent?.getStringExtra("invitation")
        worker.post {
            if (active) return@post
            active = true
            inviting = qr != null
            state.value = LinkState(true, R.string.connecting)
            try {
                pairing = if (qr != null) {
                    check(!store.paired)
                    Pairing.parse(qr, true)
                } else store.load()
                client = pairing.client()
                if (pairing.needsDiscovery) {
                    discovery = MdnsDiscovery(this, pairing, worker) {
                        if (active && socket == null && pairing.hasDiscoveredAddresses) {
                            worker.removeCallbacks(retry)
                            retries = 0
                            connect()
                        }
                    }.also { it.start() }
                }
                store.paused = false
                retries = 0
                connect()
            } catch (_: Exception) {
                finish(if (inviting) R.string.invalid_qr else R.string.store_error)
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val pause = PendingIntent.getService(this, 1, Intent(this, SyncService::class.java)
            .setAction(PAUSE), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_phone)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.sync_notice))
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, getString(R.string.pause), pause).build())
            .setOngoing(true)
            .build()
    }

    private fun connect() {
        if (!active || socket != null) return
        if (pairing.needsDiscovery && !pairing.hasDiscoveredAddresses) {
            worker.removeCallbacks(retry)
            worker.postDelayed(retry, 5_000)
            return
        }
        val current = networks.activeNetwork
        val capabilities = networks.getNetworkCapabilities(current)
        if (current == null || capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) {
            disconnected(R.string.need_wifi)
            return
        }
        try {
            val request = Request.Builder().url("wss://${pairing.serviceHost}:8765/v1/status").build()
            socket = client.newBuilder().socketFactory(current.socketFactory).build()
                .newWebSocket(request, listener)
            worker.postDelayed(deadline, 18_000)
        } catch (_: Exception) {
            disconnected()
        }
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            worker.post {
                if (socket !== webSocket) return@post
                if (inviting) send(JSONObject().put("type", "pair").put("token", pairing.secret))
                else authenticate()
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            worker.post {
                if (socket !== webSocket) return@post
                try {
                    require(text.length <= 2048)
                    handle(JSONObject(text))
                } catch (_: Exception) {
                    finish(R.string.invalid_response)
                }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            worker.post { if (socket === webSocket) disconnected() }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            worker.post {
                if (socket !== webSocket) return@post
                if (t is javax.net.ssl.SSLPeerUnverifiedException ||
                    (t is SSLException && t.cause is java.security.cert.CertificateException)) {
                    finish(R.string.identity_error)
                } else disconnected()
            }
        }
    }

    private fun handle(message: JSONObject) {
        when (message.getString("type")) {
            "compare" -> {
                check(inviting && state.value.code == null)
                val code = message.getString("code")
                require(code.matches(Regex("[0-9]{6}")))
                state.value = LinkState(true, R.string.compare, code)
                worker.removeCallbacks(deadline)
                worker.postDelayed(deadline, 120_000)
            }
            "paired" -> {
                check(inviting && state.value.code != null)
                pairing = pairing.approved(message.getString("credential"))
                try {
                    store.save(pairing)
                } catch (_: Exception) {
                    finish(R.string.store_error)
                    return
                }
                inviting = false
                state.value = LinkState(true, R.string.connecting)
                worker.removeCallbacks(deadline)
                worker.postDelayed(deadline, 12_000)
                authenticate()
            }
            "ready" -> {
                check(!inviting && !ready)
                worker.removeCallbacks(deadline)
                ready = true
                lastAck = SystemClock.elapsedRealtime()
                heartbeat.run()
            }
            "ack" -> {
                check(ready)
                val name = requireNotNull(displayName(message.getString("name")))
                retries = 0
                lastAck = SystemClock.elapsedRealtime()
                state.value = state.value.copy(active = true, message = R.string.connected, pc = name)
            }
            "file_offer_received" -> {
                check(ready && outgoingFile != null && transferId == null)
                transferId = message.getString("id")
                state.value = state.value.copy(fileMessage = R.string.file_waiting_pc)
            }
            "file_authorized" -> {
                check(ready && outgoingFile != null && message.getString("id") == transferId)
                uploadFile(message.getString("token"))
            }
            "file_declined", "file_rejected" -> {
                clearOutgoingFile()
                state.value = state.value.copy(fileMessage = R.string.file_declined)
            }
            "denied" -> finish(R.string.denied)
            else -> finish(R.string.invalid_response)
        }
    }

    private fun authenticate() {
        send(JSONObject().put("type", "auth").put("credential", pairing.secret))
    }

    private fun prepareFile(uri: Uri) {
        if (!active || !ready || socket == null || outgoingFile != null || fileCall != null || filePreparation != null) {
            state.value = state.value.copy(fileMessage = R.string.file_busy)
            return
        }
        runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        state.value = state.value.copy(fileMessage = R.string.file_preparing, fileName = null)
        preparingUri = uri
        val preparation = Thread({
            val task = Thread.currentThread()
            val result = runCatching { inspectFile(uri) }
            worker.post {
                if (filePreparation !== task) return@post
                filePreparation = null
                preparingUri = null
                if (!active || !ready) {
                    releaseUri(uri)
                    return@post
                }
                val file = result.getOrElse { error ->
                    releaseUri(uri)
                    state.value = state.value.copy(
                        fileMessage = if (error is FileTooLargeException) R.string.file_too_large else R.string.file_failed,
                    )
                    return@post
                }
                outgoingFile = file
                state.value = state.value.copy(fileMessage = R.string.file_waiting_pc, fileName = file.name)
                send(JSONObject().put("type", "file_offer")
                    .put("name", file.name).put("size", file.size).put("sha256", file.sha256))
            }
        }, "OmniBridge file hash")
        filePreparation = preparation
        preparation.start()
    }

    private fun inspectFile(uri: Uri): OutgoingFile {
        var rawName = uri.lastPathSegment ?: "phone-file"
        var reportedSize: Long? = null
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameColumn >= 0 && !cursor.isNull(nameColumn)) rawName = cursor.getString(nameColumn)
                    val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) reportedSize = cursor.getLong(sizeColumn)
                }
            }
        var name = rawName.filterNot { it.isISOControl() || it in charArrayOf('/', '\\', ':') }.trim()
        if (name.isEmpty() || name == "." || name == "..") name = "phone-file"
        while (name.toByteArray().size > 240) name = name.dropLast(1)

        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        val input = contentResolver.openInputStream(uri) ?: throw IOException("Could not read the selected file")
        input.use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                size += count
                if (size > MAX_FILE_BYTES) throw FileTooLargeException()
                digest.update(buffer, 0, count)
            }
        }
        if (reportedSize != null && reportedSize != size) throw IOException("The selected file changed while reading")
        val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return OutgoingFile(uri, name, size, hash)
    }

    private fun uploadFile(token: String) {
        val file = outgoingFile ?: return
        val currentNetwork = networks.activeNetwork
        if (currentNetwork == null) {
            finishOutgoingFile(R.string.file_failed)
            return
        }
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = file.size
            override fun isOneShot() = true

            override fun writeTo(sink: BufferedSink) {
                val stream = contentResolver.openInputStream(file.uri)
                    ?: throw IOException("Could not reopen the selected file")
                stream.use {
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = it.read(buffer)
                        if (count < 0) break
                        if (count > 0) sink.write(buffer, 0, count)
                    }
                }
            }
        }
        val request = Request.Builder()
            .url("https://${pairing.serviceHost}:8765/v1/file")
            .header("Authorization", "Bearer $token")
            .post(body)
            .build()
        val networkClient = client.newBuilder()
            .socketFactory(currentNetwork.socketFactory)
            .writeTimeout(10, java.util.concurrent.TimeUnit.MINUTES)
            .readTimeout(10, java.util.concurrent.TimeUnit.MINUTES)
            .callTimeout(11, java.util.concurrent.TimeUnit.MINUTES)
            .build()
        val call = networkClient.newCall(request)
        fileCall = call
        state.value = state.value.copy(fileMessage = R.string.file_sending, fileName = file.name)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                worker.post {
                    if (fileCall !== call) return@post
                    fileCall = null
                    clearOutgoingFile()
                    state.value = state.value.copy(fileMessage = R.string.file_failed, fileName = file.name)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                val success = response.use { it.isSuccessful }
                worker.post {
                    if (fileCall !== call) return@post
                    fileCall = null
                    clearOutgoingFile()
                    state.value = state.value.copy(
                        fileMessage = if (success) R.string.file_sent else R.string.file_failed,
                        fileName = file.name,
                    )
                }
            }
        })
    }

    private fun finishOutgoingFile(message: Int) {
        val name = outgoingFile?.name
        clearOutgoingFile()
        state.value = state.value.copy(fileMessage = message, fileName = name)
    }

    private fun clearOutgoingFile() {
        filePreparation?.interrupt()
        filePreparation = null
        preparingUri?.let(::releaseUri)
        preparingUri = null
        fileCall?.cancel()
        fileCall = null
        outgoingFile?.let { file -> releaseUri(file.uri) }
        outgoingFile = null
        transferId = null
    }

    private fun releaseUri(uri: Uri) {
        runCatching {
            contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    private fun publish() {
        if (!ready) return
        val name = getSharedPreferences("display", MODE_PRIVATE).getString("name", null)
        val data = JSONObject().put("name", name ?: "Android phone")
            .put("percent", battery.percent ?: JSONObject.NULL)
            .put("charge", battery.charge.name)
        send(JSONObject().put("type", "status").put("data", data))
    }

    private fun send(message: JSONObject) {
        if (socket?.send(message.toString()) != true) disconnected()
    }

    private fun disconnect() {
        worker.removeCallbacks(heartbeat)
        worker.removeCallbacks(deadline)
        worker.removeCallbacks(retry)
        ready = false
        clearOutgoingFile()
        socket?.cancel()
        socket = null
    }

    private fun disconnected(reason: Int = R.string.reconnecting) {
        disconnect()
        if (!active) return
        if (inviting) {
            finish(if (reason == R.string.need_wifi) reason else R.string.pair_failed)
            return
        }
        state.value = LinkState(true, reason)
        // Older Android releases do not report every mDNS host-address update. Re-browse
        // after a failed socket so stale IP candidates are discarded and resolved again.
        if (reason != R.string.need_wifi) discovery?.restart()
        val delay = (1000L shl retries).coerceAtMost(30_000)
        retries = (retries + 1).coerceAtMost(5)
        worker.postDelayed(retry, delay + Random.nextLong(500))
    }

    private fun finish(message: Int, forget: Boolean = false) {
        active = false
        disconnect()
        var result = message
        if (store.paired) store.paused = true
        if (forget) {
            result = try {
                store.forget()
                R.string.unpaired
            } catch (_: Exception) { R.string.store_error }
        }
        state.value = LinkState(message = result)
        stopSelf()
    }

    override fun onDestroy() {
        discovery?.stop()
        discovery = null
        unregisterReceiver(receiver)
        networks.unregisterNetworkCallback(network)
        worker.post {
            active = false
            disconnect()
            if (state.value.active) state.value = LinkState(message = R.string.paused)
            thread.quitSafely()
        }
        super.onDestroy()
    }
}
