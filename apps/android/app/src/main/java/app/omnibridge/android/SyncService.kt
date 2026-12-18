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
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import javax.net.ssl.SSLException
import kotlin.random.Random

internal data class LinkState(
    val active: Boolean = false,
    val message: Int = R.string.unpaired,
    val code: String? = null,
    val pc: String? = null,
)

// All mutable connection state is confined to one worker. UI and notification actions
// enter via service commands. A callback from an old socket cannot affect a new one.
class SyncService : Service() {
    companion object {
        internal val state = MutableStateFlow(LinkState())
        private const val CHANNEL = "phone-status"
        private const val PAUSE = "pause"
        private const val FORGET = "forget"

        internal fun start(context: Context, invitation: String? = null) {
            val intent = Intent(context, SyncService::class.java).putExtra("invitation", invitation)
            context.startForegroundService(intent)
        }

        internal fun stop(context: Context, forget: Boolean = false) {
            context.startService(Intent(context, SyncService::class.java)
                .setAction(if (forget) FORGET else PAUSE))
        }
    }

    private val thread = HandlerThread("OmniBridge status")
    private lateinit var worker: Handler
    private val store by lazy { PairingStore(this) }
    private val networks by lazy { getSystemService(ConnectivityManager::class.java) }
    private lateinit var pairing: Pairing
    private lateinit var client: OkHttpClient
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
        val current = networks.activeNetwork
        val capabilities = networks.getNetworkCapabilities(current)
        if (current == null || capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) {
            disconnected(R.string.need_wifi)
            return
        }
        try {
            val request = Request.Builder().url("wss://${pairing.host}:8765/v1/status").build()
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
                state.value = LinkState(true, R.string.connected, pc = name)
            }
            "denied" -> finish(R.string.denied)
            else -> finish(R.string.invalid_response)
        }
    }

    private fun authenticate() {
        send(JSONObject().put("type", "auth").put("credential", pairing.secret))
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
