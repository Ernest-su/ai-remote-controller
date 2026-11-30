@file:Suppress("DEPRECATION")
package ernest.airc

import android.content.Context
import android.hardware.Camera
import android.graphics.ImageFormat
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun CatalogQrScanner(onDismiss: () -> Unit, onResult: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val result by rememberUpdatedState(onResult)
    var error by remember { mutableStateOf<String?>(null) }
    val preview = remember { CatalogCameraView(context, { result(it) }, { error = it }) }
    DisposableEffect(preview, lifecycle) {
        val observer = LifecycleEventObserver { _, _ -> preview.setActive(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
        lifecycle.addObserver(observer)
        preview.setActive(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        onDispose { lifecycle.removeObserver(observer); preview.close() }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("扫描应用二维码") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("将 APK 或应用列表地址二维码放入取景框。")
            AndroidView({ preview }, Modifier.fillMaxWidth().height(240.dp))
            error?.let { Text(it, color = RemoteColors.Warning) }
        }
    }, confirmButton = { TextButton(onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") } })
}

/** Camera is owned by this dialog and released whenever the app leaves the foreground. */
private class CatalogCameraView(context: Context, val result: (String) -> Unit, val error: (String) -> Unit) :
    SurfaceView(context), SurfaceHolder.Callback, AutoCloseable {
    private var camera: Camera? = null
    private var active = false
    private var surfaceReady = false
    private var closed = false
    private val decoding = AtomicBoolean(false)
    private val completed = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor()
    private var lastFrame = 0L
    init { holder.addCallback(this) }
    fun setActive(value: Boolean) { active = value; updateCamera() }
    override fun surfaceCreated(holder: SurfaceHolder) { surfaceReady = true; updateCamera() }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
    override fun surfaceDestroyed(holder: SurfaceHolder) { surfaceReady = false; stop() }
    private fun updateCamera() {
        if (!active || !surfaceReady || closed) { stop(); return }
        if (camera != null) return
        try {
            val id = (0 until Camera.getNumberOfCameras()).firstOrNull { index ->
                val info = Camera.CameraInfo(); Camera.getCameraInfo(index, info); info.facing == Camera.CameraInfo.CAMERA_FACING_BACK
            } ?: kotlin.error("此设备没有后置相机")
            val opened = Camera.open(id); camera = opened
            val parameters = opened.parameters
            val size = parameters.supportedPreviewSizes.filter { it.width <= 1280 }.maxByOrNull { it.width * it.height }
                ?: parameters.supportedPreviewSizes.minBy { it.width * it.height }
            parameters.setPreviewSize(size.width, size.height)
            parameters.previewFormat = ImageFormat.NV21
            if (Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE in parameters.supportedFocusModes.orEmpty()) parameters.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            opened.parameters = parameters
            val info = Camera.CameraInfo(); Camera.getCameraInfo(id, info)
            val rotation = when (display?.rotation) { android.view.Surface.ROTATION_90 -> 90; android.view.Surface.ROTATION_180 -> 180; android.view.Surface.ROTATION_270 -> 270; else -> 0 }
            opened.setDisplayOrientation((info.orientation - rotation + 360) % 360)
            opened.setPreviewDisplay(holder)
            opened.setPreviewCallback { data, _ ->
                if (data != null && !closed && !completed.get() && android.os.SystemClock.elapsedRealtime() - lastFrame >= 200 && decoding.compareAndSet(false, true)) {
                    lastFrame = android.os.SystemClock.elapsedRealtime()
                    val copy = data.copyOf(size.width * size.height)
                    executor.execute {
                        try {
                            val text = decodeCatalogQr(copy, size.width, size.height)
                            text?.let { value -> post {
                                if (!closed && active && completed.compareAndSet(false, true)) { stop(); result(value) }
                            } }
                        } finally { decoding.set(false) }
                    }
                }
            }
            opened.startPreview()
        } catch (e: Exception) { stop(); error("无法打开相机：${e.message ?: "请检查权限"}") }
    }
    private fun stop() { camera?.let { runCatching { it.setPreviewCallback(null); it.stopPreview() }; it.release() }; camera = null }
    override fun close() { closed = true; stop(); holder.removeCallback(this); executor.shutdownNow() }
}
