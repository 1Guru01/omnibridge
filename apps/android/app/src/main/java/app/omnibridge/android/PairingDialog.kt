package app.omnibridge.android

import android.Manifest.permission
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun Context.hasLocalAccess() = Build.VERSION.SDK_INT < 37 ||
    checkSelfPermission(permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

@Composable
internal fun PairingDialog(link: LinkState, paired: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scanning by remember { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<Int?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var decoding by remember { mutableStateOf(false) }
    fun accept(qr: String?) {
        scanning = false
        if (qr == null || qr.length !in 1..2048) error = R.string.invalid_qr
        else SyncService.start(context, qr)
    }
    val image = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            decoding = true
            scope.launch {
                val qr = withContext(Dispatchers.IO) {
                    runCatching { readQrImage(context, uri) }.getOrNull()
                }
                decoding = false
                accept(qr)
            }
        }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) SyncService.sendFile(context, uri)
    }

    fun proceed() {
        when {
            !context.hasLocalAccess() -> error = R.string.lan_required
            mode == "resume" -> SyncService.start(context)
            mode == "image" -> image.launch(Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true))
            context.checkSelfPermission(permission.CAMERA) == PackageManager.PERMISSION_GRANTED ->
                scanning = true
            else -> error = R.string.camera_required
        }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        proceed()
    }
    fun request(action: String) {
        mode = action
        error = null
        val needed = buildList {
            if (Build.VERSION.SDK_INT >= 37 && !context.hasLocalAccess()) add(permission.ACCESS_LOCAL_NETWORK)
            if (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                add(permission.POST_NOTIFICATIONS)
            if (action == "scan" && context.checkSelfPermission(permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                add(permission.CAMERA)
        }
        if (needed.isEmpty()) proceed() else permissions.launch(needed.toTypedArray())
    }
    fun dismiss() {
        if (link.active && !paired) SyncService.stop(context)
        close()
    }
    AlertDialog(
        onDismissRequest = { dismiss() },
        title = { Text(stringResource(if (paired) R.string.manage else R.string.pair_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    scanning -> QrScanner(::accept)
                    link.code != null -> {
                        Text(stringResource(R.string.compare))
                        Text(link.code, style = MaterialTheme.typography.displaySmall,
                            color = MaterialTheme.colorScheme.primary)
                    }
                    else -> {
                        if (paired || link.active || link.message != R.string.unpaired) {
                            Text(stringResource(link.message))
                        }
                        if (!link.active && !paired) {
                            Text(stringResource(R.string.pair_content))
                            Button(enabled = !decoding, onClick = { request("scan") }) {
                                Text(stringResource(R.string.scan_qr))
                            }
                            TextButton(enabled = !decoding, onClick = { request("image") }) {
                                Text(stringResource(R.string.open_image))
                            }
                        }
                        if (paired) {
                            Text(stringResource(R.string.sharing_details))
                            TextButton(enabled = link.pc != null, onClick = {
                                filePicker.launch(arrayOf("*/*"))
                            }) {
                                Text(stringResource(R.string.send_file))
                            }
                            link.fileMessage?.let { message ->
                                Text(stringResource(message, link.fileName.orEmpty()))
                            }
                            TextButton(onClick = {
                                if (link.active) SyncService.stop(context) else request("resume")
                            }) {
                                Text(stringResource(if (link.active) R.string.pause else R.string.resume_sync))
                            }
                            if (confirm) Text(stringResource(R.string.forget_warning))
                            TextButton(onClick = {
                                if (confirm) {
                                    SyncService.stop(context, forget = true)
                                    close()
                                } else confirm = true
                            }) {
                                Text(stringResource(if (confirm) R.string.confirm_forget else R.string.forget))
                            }
                        }
                    }
                }
                error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = { dismiss() }) {
                Text(stringResource(if (paired) R.string.done else R.string.cancel))
            }
        },
    )
}
