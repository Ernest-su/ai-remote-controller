package ernest.airc.harmony

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import ernest.airc.*
import kotlin.io.encoding.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import kotlin.math.roundToInt

private const val IMAGE_LIMIT = 16 * 1024 * 1024
private val previewJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class TextPreview(val text: String, val encoding: String)

private sealed interface Preview {
    data class Text(val value: TextPreview, val truncated: Boolean) : Preview
    data class Bitmap(val value: ImageBitmap) : Preview
    data class Failure(val message: String) : Preview
}

internal class HarmonyFileThumbnails {
    private val permits = Semaphore(2)
    private val cache = linkedMapOf<String, FileThumbnailContent>()

    fun cached(path: String): FileThumbnailContent? = cache[path]

    suspend fun load(root: String, path: String, kind: FilePreviewKind, apk: Boolean): FileThumbnailContent =
        permits.withPermit {
            cache[path]?.let { return@withPermit it }
            val thumbnail = try {
                withTimeoutOrNull(15_000) {
                    if (apk) {
                        FileThumbnailContent(bitmap = thumbnailBitmap(HarmonyTransport.apkIcon(root, path)))
                    } else {
                        HarmonyTransport.fileBrowserTarget().usePreview(root, path) { descriptor, id ->
                            when (kind) {
                                FilePreviewKind.TEXT -> FileThumbnailContent(text = readHarmonyText(descriptor, id, 2048).text.take(300))
                                FilePreviewKind.IMAGE -> {
                                    check(descriptor.sizeBytes in 1..IMAGE_LIMIT.toLong())
                                    val encoded = readHarmonyPreview(descriptor, id, IMAGE_LIMIT, text = false)
                                    FileThumbnailContent(bitmap = thumbnailBitmap(Base64.decode(encoded)))
                                }
                                FilePreviewKind.AUDIO, FilePreviewKind.VIDEO -> {
                                    val request = buildJsonObject {
                                        put("path", descriptor.dataPath)
                                        put("size", descriptor.sizeBytes)
                                    }
                                    val operation = if (kind == FilePreviewKind.AUDIO) "file-album-cover" else "file-video-thumbnail"
                                    val encoded = HarmonyFileDownloads.call(id, operation, request.toString())
                                    FileThumbnailContent(bitmap = thumbnailBitmap(Base64.decode(encoded)))
                                }
                            }
                        }
                    }
                } ?: FileThumbnailContent()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                FileThumbnailContent()
            }
            currentCoroutineContext().ensureActive()
            if (cache.size == 64) cache.remove(cache.keys.first())
            cache[path] = thumbnail
            thumbnail
        }
}

private suspend fun thumbnailBitmap(bytes: ByteArray): ImageBitmap = withContext(Dispatchers.Default) {
    val image = Image.makeFromEncoded(bytes)
    try {
        check(image.width.toLong() * image.height <= 32_000_000L)
        val scale = (160f / maxOf(image.width, image.height)).coerceAtMost(1f)
        val width = (image.width * scale).roundToInt().coerceAtLeast(1)
        val height = (image.height * scale).roundToInt().coerceAtLeast(1)
        val surface = Surface.makeRasterN32Premul(width, height)
        try {
            surface.canvas.drawImageRect(image, Rect.makeWH(width.toFloat(), height.toFloat()))
            surface.makeImageSnapshot().toComposeImageBitmap()
        } finally {
            surface.close()
        }
    } finally {
        image.close()
    }
}

@Composable
internal fun HarmonyFileThumbnail(
    entry: TargetFileEntry,
    modifier: Modifier,
    thumbnails: HarmonyFileThumbnails,
    root: String,
    path: String,
    available: Boolean,
) = FileEntryThumbnail(entry, modifier, thumbnails, path, available,
    cached = { thumbnails.cached(path) },
) { kind, apk -> thumbnails.load(root, path, kind, apk) }

@Composable
internal fun HarmonyFilePreview(root: String, path: String, entry: TargetFileEntry, session: String?) {
    val preview by produceState<Preview?>(null, root, path, entry, session) {
        value = null
        try {
            value = withTimeout(30_000) { loadPreview(root, path, filePreviewKind(entry) == FilePreviewKind.TEXT) }
        } catch (_: TimeoutCancellationException) {
            value = Preview.Failure("预览超时，请重新打开")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            value = Preview.Failure(error.message ?: "无法预览文件")
        }
    }
    when (val content = preview) {
        null -> LinearProgressIndicator()
        is Preview.Text -> FileTextPreview(content.value.text, content.value.encoding, content.truncated)
        is Preview.Bitmap -> FileImagePreview(content.value)
        is Preview.Failure -> ManagementMessage(content.message, error = true)
    }
}

private suspend fun loadPreview(root: String, path: String, text: Boolean): Preview =
    HarmonyTransport.fileBrowserTarget().usePreview(root, path) { descriptor, id ->
        if (text) {
            val textPreview = readHarmonyText(descriptor, id, TEXT_WARNING_BYTES)
            Preview.Text(TextPreview(textPreview.text, textPreview.encoding), descriptor.sizeBytes > TEXT_WARNING_BYTES)
        } else {
            check(descriptor.sizeBytes in 1..IMAGE_LIMIT.toLong()) { "图片为空或超过 16 MB，请下载后查看" }
            val result = readHarmonyPreview(descriptor, id, IMAGE_LIMIT, text = false)
            withContext(Dispatchers.Default) {
                val image = Image.makeFromEncoded(Base64.decode(result))
                check(image.width.toLong() * image.height <= 32_000_000L) { "图片尺寸过大，请下载后查看" }
                Preview.Bitmap(image.toComposeImageBitmap())
            }
        }
    }

@Serializable
internal data class HarmonyDecodedText(val text: String, val encoding: String, val bom: Int, val sha256: String?)

internal suspend fun readHarmonyText(descriptor: FilePreviewResource, id: String, limit: Int): HarmonyDecodedText {
    if (descriptor.sizeBytes == 0L) return HarmonyDecodedText("", "UTF-8", 0,
        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
    return previewJson.decodeFromString<HarmonyDecodedText>(readHarmonyPreview(descriptor, id, limit, text = true))
}

private suspend fun readHarmonyPreview(descriptor: FilePreviewResource, id: String, limit: Int, text: Boolean): String {
    val request = buildJsonObject {
        put("path", descriptor.dataPath)
        put("size", descriptor.sizeBytes)
        put("limit", limit)
        put("length", minOf(descriptor.sizeBytes, limit.toLong()))
        put("text", text)
    }
    return HarmonyFileDownloads.call(id, "file-preview", request.toString())
}

internal suspend fun <T> FileBrowserTarget.usePreview(
    root: String, path: String, read: suspend (FilePreviewResource, String) -> T,
): T {
    val descriptor = withContext(NonCancellable) {
        previewJson.decodeFromString<FilePreviewResource>(request("files.preview", buildJsonObject {
            put("root", root); put("path", path)
        }))
    }
    check(descriptor.hasValidDataPath()) { "预览资源地址无效" }
    val id = HarmonyTransport.nextId()
    try {
        currentCoroutineContext().ensureActive()
        checkCurrent()
        check(descriptor.matchesTarget(root, path)) { "预览目标响应不匹配" }
        return read(descriptor, id).also { checkCurrent() }
    } finally {
        dispatch(id, "file-preview-cancel", "")
        withContext(NonCancellable) {
            withTimeoutOrNull(3000) {
                runCatching { request("files.preview_close", buildJsonObject { put("id", descriptor.id) }) }
            }
        }
    }
}

@Serializable
internal data class HarmonyFilePlaybackState(
    val ready: Boolean = false,
    val playing: Boolean = false,
    val position: Long = 0,
    val duration: Long = 0,
    val error: String? = null,
)

internal object HarmonyFilePlayback {
    private val sessions = mutableMapOf<String, MutableStateFlow<HarmonyFilePlaybackState>>()

    fun attach(id: String, state: MutableStateFlow<HarmonyFilePlaybackState>) { sessions[id] = state }
    fun detach(id: String) { sessions.remove(id) }
    fun receive(id: String, payload: String) {
        val session = sessions[id] ?: return
        runCatching { previewJson.decodeFromString<HarmonyFilePlaybackState>(payload) }
            .getOrNull()?.let { session.value = it }
    }
}

private data class PlaybackSession(
    val id: String = "",
    val state: MutableStateFlow<HarmonyFilePlaybackState> = MutableStateFlow(HarmonyFilePlaybackState()),
)

@Composable
internal fun HarmonyFilePlayer(root: String, path: String, video: Boolean, session: String?) {
    val playback by produceState(PlaybackSession(), root, path, video, session) {
        value = PlaybackSession()
        try {
            HarmonyTransport.fileBrowserTarget().usePreview(root, path) { descriptor, id ->
                check(descriptor.sizeBytes > 0) { "文件为空" }
                val active = PlaybackSession(id)
                HarmonyFilePlayback.attach(id, active.state)
                value = active
                try {
                    HarmonyFileDownloads.call(id, "file-player-open", buildJsonObject {
                        put("path", descriptor.dataPath)
                    }.toString())
                    value = PlaybackSession()
                } finally {
                    HarmonyFilePlayback.detach(id)
                    dispatch(id, "file-player-close", "")
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            value = PlaybackSession(state = MutableStateFlow(HarmonyFilePlaybackState(
                error = error.message ?: "无法播放文件",
            )))
        }
    }
    val state by playback.state.collectAsState()
    val id = playback.id
    if (video) key(id) {
        Box(Modifier.fillMaxWidth().height(RemoteDimensions.FilePreviewHeight).testTag("file-video-preview")
            .onGloballyPositioned { coordinates ->
                if (id.isEmpty()) return@onGloballyPositioned
                val frame = coordinates.boundsInWindow()
                dispatch(id, "file-player-frame", buildJsonObject {
                    put("x", frame.left); put("y", frame.top)
                    put("width", frame.width); put("height", frame.height)
                }.toString())
            })
    }
    if (!state.ready && state.error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    key(id) {
        FilePlaybackControls(
            video, state.ready, state.playing, state.position, state.duration, state.error,
            onTogglePlay = { dispatch(id, "file-player-command", if (state.playing) "pause" else "play") },
            onStop = { dispatch(id, "file-player-command", "stop") },
            onSeek = { dispatch(id, "file-player-seek", it.toString()) },
        )
    }
}
