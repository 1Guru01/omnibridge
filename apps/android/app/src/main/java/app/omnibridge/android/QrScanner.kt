package app.omnibridge.android

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private fun decode(source: LuminanceSource): String? = try {
    QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
} catch (_: ReaderException) {
    null
}

private fun readFrame(frame: ImageProxy): String? {
    // The first YUV plane already contains luminance. Rows can include alignment padding.
    val y = frame.planes[0]
    val bytes = ByteArray(y.buffer.remaining())
    y.buffer.get(bytes)
    return decode(PlanarYUVLuminanceSource(bytes, y.rowStride, frame.height, 0, 0,
        frame.width, frame.height, false))
}

@Composable
internal fun QrScanner(onResult: (String?) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember(context) { PreviewView(context) }
    AndroidView(factory = { view }, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
    DisposableEffect(owner, view) {
        val main = ContextCompat.getMainExecutor(context)
        val executor = Executors.newSingleThreadExecutor()
        val camera = ProcessCameraProvider.getInstance(context)
        val active = AtomicBoolean(true)
        val preview = androidx.camera.core.Preview.Builder().build()
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        var provider: ProcessCameraProvider? = null
        camera.addListener({
            if (!active.get()) return@addListener
            try {
                provider = camera.get()
                preview.surfaceProvider = view.surfaceProvider
                analysis.setAnalyzer(executor) { frame ->
                    try {
                        val text = readFrame(frame)
                        if (text != null) main.execute {
                            if (active.getAndSet(false)) onResult(text)
                        }
                    } finally { frame.close() }
                }
                provider?.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (_: Exception) {
                if (active.getAndSet(false)) onResult(null)
            }
        }, main)
        onDispose {
            active.set(false)
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            executor.shutdown()
        }
    }
}

// The emulator can open a local picture of the same QR. It follows the identical TLS and approval flow.
internal fun readQrImage(context: Context, uri: Uri): String? {
    require(uri.scheme == "content")
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    require(bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192)
    val options = BitmapFactory.Options().apply {
        while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize.coerceAtLeast(1) > 2048) {
            inSampleSize = inSampleSize.coerceAtLeast(1) * 2
        }
    }
    val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        ?: return null
    try {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return decode(RGBLuminanceSource(w, h, pixels))
    } finally { bitmap.recycle() }
}
