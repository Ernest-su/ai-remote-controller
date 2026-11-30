package ernest.airc

import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ScreenshotPanel(image: ImageBitmap?, loading: Boolean, available: Boolean, error: String?,
    onCapture: () -> Unit, onSave: (() -> Unit)?, onShare: (() -> Unit)? = null, preview: (@Composable () -> Unit)? = null, unavailableMessage: String = "请连接支持截图工具的服务。", fullscreen: Boolean = false, saving: Boolean = false, sharing: Boolean = false,
    scrollState: ScrollState = rememberScrollState(),
) = PageContent(Modifier.testTag("screenshot-page"), spacing = if(fullscreen) 0.dp else 16.dp,
    contentPadding = if(fullscreen) 0.dp else 16.dp, scrollState = scrollState) {
    preview?.invoke()
    if(!fullscreen) Panel {
        SectionTitle("单张截图", "获取目标当前画面，可刷新、保存。")
        ActionButton(if (loading) "正在获取截图…" else "获取 / 刷新截图", available && !loading, onCapture)
        if (!available) Text(unavailableMessage, color = RemoteColors.Secondary)
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = RemoteColors.Secondary) }
        if (image != null) {
            Image(image, "目标设备截图预览", Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 360.dp).testTag("screenshot-preview"), contentScale = ContentScale.Fit)
            val canExport = !loading && !saving && !sharing
            onSave?.let { ActionButton(if (saving) "正在保存…" else "保存 PNG", canExport, it) }
            onShare?.let { share ->
                OutlinedButton(
                    share, enabled = canExport, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.small,
                ) { Text(if (sharing) "正在准备分享…" else "分享截图") }
            }
        } else if (!loading) Text("尚未获取截图。", color = RemoteColors.Secondary)
    }
}

/** Replacing a capture immediately clears the previous preview and its decode result. */
@Composable
fun rememberScreenshotImage(png: ByteArray?, decode: (ByteArray) -> ImageBitmap?): Result<ImageBitmap>? {
    if (png == null) return null
    return key(png) {
        produceState<Result<ImageBitmap>?>(null) {
            value = try {
                Result.success(withContext(Dispatchers.Default) { checkNotNull(decode(png)) })
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Result.failure(error)
            }
        }.value
    }
}
