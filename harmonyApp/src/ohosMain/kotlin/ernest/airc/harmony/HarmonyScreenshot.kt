package ernest.airc.harmony

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import ernest.airc.CompactMirrorControls
import ernest.airc.ActionButton
import ernest.airc.FullscreenScreenPreview
import ernest.airc.rememberContinuousPreviewImage
import ernest.airc.LocalRemoteKeySender
import ernest.airc.MirrorOverlayTheme
import ernest.airc.FloatingMirrorRemoteLayout
import ernest.airc.MirrorFullscreenActions
import ernest.airc.MirrorInlineToolbar
import ernest.airc.MirrorToolbarAction
import ernest.airc.TvInputFocusPrompt
import ernest.airc.RemoteColors
import ernest.airc.RemoteKeySender
import ernest.airc.Panel
import ernest.airc.PreviewQualitySelector
import ernest.airc.ManagementIcons
import ernest.airc.ManagementDialog
import ernest.airc.ScreenPreviewController
import ernest.airc.ScreenPreviewPanel
import ernest.airc.ScreenshotController
import ernest.airc.ScreenshotPanel
import ernest.airc.ScreenshotState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.skia.Image

@Composable
internal fun HarmonyScreenshot(
    controller: ScreenshotController,
    state: ScreenshotState,
    decoded: Result<ImageBitmap>?,
    available: Boolean,
    previewController: ScreenPreviewController,
    previewAvailable: Boolean,
    fullscreen: Boolean,
    onFullscreen: (Boolean) -> Unit,
    remoteEnabled: Boolean,
    sendKey: (String) -> Unit,
    keySender: RemoteKeySender,
    remoteOffset: MutableState<Offset>,
    remoteCompact: MutableState<Boolean>,
    fullRemote: @Composable () -> Unit,
    mirrorSession: String?,
    onMirrorFullscreen: () -> Unit,
    mirrorAvailable: Boolean,
    startMirror: () -> Unit,
    onTvInput: () -> Unit,
    tvInputEnabled: Boolean,
) {
    val scope = rememberCoroutineScope()
    val previewControls = rememberSaveableStateHolder()
    var saving by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var exportMessage by remember { mutableStateOf<String?>(null) }
    val previewState by previewController.state.collectAsState()
    val mirrorState by HarmonyMirror.state.collectAsState()
    val quality by HarmonyMirror.quality.collectAsState()
    val previewImage = rememberContinuousPreviewImage(previewState.frame) { Image.makeFromEncoded(it).toComposeImageBitmap() }
    LaunchedEffect(previewState.running) {
        if (!previewState.running) onFullscreen(false)
    }
    val decodeError = "截图无法解码，请重新获取。".takeIf { decoded?.isFailure == true }
    val fullImage = previewImage
    if (fullscreen && fullImage != null) {
        var remoteVisible by rememberSaveable { mutableStateOf(false) }
        FullscreenScreenPreview(
            fullImage, { onFullscreen(false) },
            { onFullscreen(false); previewController.stop() },
            onTvInput = onTvInput, tvInputEnabled = tvInputEnabled,
            remoteVisible = remoteVisible, onToggleRemote = { remoteVisible = !remoteVisible },
            overlay = {
                if (remoteVisible) {
                    CompositionLocalProvider(LocalRemoteKeySender provides keySender) {
                        HarmonyFloatingRemote(remoteEnabled, sendKey, remoteOffset, remoteCompact, fullRemote) { remoteVisible = false }
                    }
                }
            },
        )
        return
    }
    fun exportScreenshot(share: Boolean) {
        val png = state.png ?: return
        if (saving || sharing) return
        saving = !share
        sharing = share
        exportMessage = null
        scope.launch {
            try {
                exportMessage = HarmonyTransport.exportScreenshot(png, share).ifBlank { null }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                exportMessage = error.message ?: if (share) "无法分享截图" else "无法保存 PNG"
            } finally {
                saving = false
                sharing = false
            }
        }
    }
    ScreenshotPanel(
        decoded?.getOrNull(), state.loading, available, state.error ?: decodeError ?: exportMessage,
        onCapture = {
            exportMessage = null
            controller.refresh(available)
        },
        onSave = { exportScreenshot(false) },
        onShare = { exportScreenshot(true) },
        preview = {
            Panel {
                val currentMirror = mirrorState.takeIf { it.session == mirrorSession }
                val id = currentMirror?.id
                val showingMirror = currentMirror != null && id != null &&
                    (!currentMirror.closing || currentMirror.restarting)
                MirrorInlineToolbar(
                    title = "高帧率镜像",
                    fullscreenLabel = "全屏镜像",
                    fullscreenEnabled = showingMirror && currentMirror?.hasFrame == true,
                    onFullscreen = onMirrorFullscreen,
                    onTvInput = onTvInput,
                    tvInputEnabled = tvInputEnabled,
                ) {
                    MirrorToolbarAction("停止高帧率镜像", "mirror-stop", showingMirror, onClick = { HarmonyMirror.stop() }) {
                        Icon(ManagementIcons.Stop, null)
                    }
                }
                Text("通过设备页配置的 ADB 连接电视，无音频。", color = RemoteColors.Secondary)
                PreviewQualitySelector(quality, HarmonyMirror::selectQuality,
                    enabled = mirrorState.id == null || currentMirror?.let { it.hasFrame && !it.closing } == true)
                val failed = currentMirror?.failed == true
                val message = currentMirror?.message ?: "正在关闭镜像…".takeIf { mirrorState.closing }
                message?.let { Text(it, color = if (failed) RemoteColors.Warning else RemoteColors.Secondary) }
                if (showingMirror && currentMirror != null && id != null) {
                    currentMirror.frameSize?.let { Text("${it.width} × ${it.height}") }
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).onGloballyPositioned { coordinates ->
                        val frame = coordinates.boundsInWindow()
                        dispatch(id, "mirror-frame", buildJsonObject {
                            put("x", frame.left); put("y", frame.top)
                            put("width", frame.width); put("height", frame.height)
                        }.toString())
                    })
                } else {
                    ActionButton(
                        if (failed) "重试高帧率镜像" else "开始高帧率镜像",
                        mirrorAvailable && mirrorState.id == null && !previewState.running && !previewState.stopping,
                        startMirror,
                    )
                }
            }
            previewControls.SaveableStateProvider("screen-preview") {
                val canStartPreview = previewAvailable && mirrorState.id == null
                ScreenPreviewPanel(
                    previewState, previewImage, canStartPreview,
                    onStart = { interval -> previewController.start(interval, canStartPreview) },
                    onStop = previewController::stop,
                    onFullscreen = { onFullscreen(true) },
                )
            }
        },
        saving = saving,
        sharing = sharing,
    )
}

@Composable
internal fun HarmonyNativeMirrorOverlay(
    mirror: HarmonyMirrorState,
    remoteEnabled: Boolean,
    keySender: RemoteKeySender,
    sendKey: (String) -> Unit,
    remoteOffset: MutableState<Offset>,
    remoteCompact: MutableState<Boolean>,
    fullRemote: @Composable () -> Unit,
    onExit: () -> Unit,
    onTvInput: () -> Unit,
    tvInputEnabled: Boolean,
    videoTouchEnabled: Boolean,
    showTvFocusPrompt: Boolean,
    openFocusedTvInput: () -> Unit,
) {
    var remoteVisible by remember(mirror.id) { mutableStateOf(false) }
    var showQuality by remember(mirror.id) { mutableStateOf(false) }
    val quality by HarmonyMirror.quality.collectAsState()
    MirrorOverlayTheme(enabled = true) {
        if (showQuality) {
            ManagementDialog("镜像画质", "mirror-quality", { showQuality = false }) {
                PreviewQualitySelector(quality, { selected ->
                    showQuality = false
                    HarmonyMirror.selectQuality(selected)
                })
            }
        }
        Box(Modifier.fillMaxSize()) {
            if (videoTouchEnabled && mirror.hasFrame && mirror.id != null && mirror.frameSize != null) {
                MirrorVideoTouchLayer(mirror.id, mirror.frameSize, Modifier.fillMaxSize().padding(top = 72.dp))
            }
            if (remoteVisible) {
                Box(Modifier.fillMaxSize().padding(top = 72.dp)) {
                    CompositionLocalProvider(LocalRemoteKeySender provides keySender) {
                        HarmonyFloatingRemote(remoteEnabled, sendKey, remoteOffset, remoteCompact, fullRemote) { remoteVisible = false }
                    }
                }
            }
            MirrorFullscreenActions(
                remoteVisible = remoteVisible, onRemote = { remoteVisible = !remoteVisible },
                onExit = onExit, onTvInput = onTvInput,
                modifier = Modifier.fillMaxWidth(),
                tvInputEnabled = tvInputEnabled, remoteEnabled = remoteEnabled,
                status = {
                    TextButton(
                        onClick = { showQuality = true },
                        enabled = !mirror.closing,
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Column {
                            Text("画质 · ${quality.title}", color = RemoteColors.Text, maxLines = 1)
                            val status = if (mirror.restarting) mirror.message else
                                mirror.frameSize?.let { "${it.width} × ${it.height}" } ?: mirror.message
                            status?.let {
                                Text(it, color = RemoteColors.Text, maxLines = 1,
                                    style = MaterialTheme.typography.bodySmall,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                        }
                    }
                },
            )
            TvInputFocusPrompt(showTvFocusPrompt, openFocusedTvInput, Modifier.align(Alignment.BottomCenter).padding(16.dp))
        }
    }
}

@Composable
private fun MirrorVideoTouchLayer(sessionId: String, frameSize: IntSize, modifier: Modifier) {
    val ratio = frameSize.width.toFloat() / frameSize.height
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val videoWidth = minOf(maxWidth, maxHeight * ratio)
        Box(Modifier.size(videoWidth, videoWidth / ratio).pointerInput(sessionId, frameSize) {
            val pointers = mutableMapOf<PointerId, Offset>()
            fun send(action: Int, id: PointerId, point: Offset, pressure: Float) {
                if (size.width > 0 && size.height > 0) {
                    HarmonyMirror.touch(sessionId, action, id.value, point.x / size.width, point.y / size.height, pressure)
                }
            }
            try {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { change ->
                            val previous = pointers[change.id]
                            val insideVideo = change.position.x >= 0f && change.position.x < size.width &&
                                change.position.y >= 0f && change.position.y < size.height
                            when {
                                !change.previousPressed && change.pressed && !change.isConsumed && insideVideo -> {
                                    pointers[change.id] = change.position
                                    send(0, change.id, change.position, change.pressure)
                                    change.consume()
                                }
                                previous != null && !change.pressed -> {
                                    pointers.remove(change.id)
                                    send(1, change.id, change.position, 0f)
                                    change.consume()
                                }
                                previous != null && previous != change.position -> {
                                    pointers[change.id] = change.position
                                    send(2, change.id, change.position, change.pressure)
                                    change.consume()
                                }
                            }
                        }
                    }
                }
            } finally {
                pointers.forEach { (id, position) -> send(3, id, position, 0f) }
            }
        })
    }
}

@Composable
private fun HarmonyFloatingRemote(
    enabled: Boolean,
    sendKey: (String) -> Unit,
    position: MutableState<Offset>,
    compactMode: MutableState<Boolean>,
    fullRemote: @Composable () -> Unit,
    onClose: () -> Unit,
) {
    val transparency by HarmonyMirror.transparency.collectAsState()
    val active by harmonyPageActive.collectAsState()
    val keySender = LocalRemoteKeySender.current
    FloatingMirrorRemoteLayout(
        position, compactMode, transparency, active, { keySender?.cancelAll() }, onClose, RemoteColors.Surface,
        modifier = Modifier.imePadding(),
        layoutIcon = { Icon(ManagementIcons.Device, null) },
        compactRemote = { CompactMirrorControls(enabled, sendKey, it) },
        fullRemote = fullRemote,
    )
}
