package ernest.airc

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import ernest.ascrcpy.scrcpy.ScrcpyState
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

private val screenshotShareMutex = Mutex()

@Composable
internal fun ScreenshotScreen(
    state: RemoteUiState,
    model: RemoteViewModel,
    fullscreen: Boolean = false,
    onFullscreen: (Boolean) -> Unit = {},
    screenshot: ScreenshotState = model.screenshots.state.collectAsState().value,
    decoded: Result<ImageBitmap>? = rememberScreenshotImage(screenshot.png) { decodePreviewBitmap(it, 2048) },
    scrollState: ScrollState = rememberScrollState(),
) {
    val activity=LocalContext.current as? android.app.Activity
    DisposableEffect(fullscreen,activity) {
        val window=activity?.window
        val controller=window?.let { androidx.core.view.WindowCompat.getInsetsController(it,it.decorView) }
        val wasVisible=window?.decorView?.let { androidx.core.view.ViewCompat.getRootWindowInsets(it)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.systemBars()) } ?: true
        if(fullscreen) {
            controller?.systemBarsBehavior=androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        onDispose { if(fullscreen && wasVisible) controller?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val lowPreview = model.screenPreview
    val lowState by lowPreview.state.collectAsState()
    val mirrorState by model.ascrcpyPreview.state.collectAsState()
    val lowSupported = "screen.preview_start" in state.tools && "screen.preview_stop" in state.tools
    val lowAvailable = lowSupported && state.connected && !state.busy && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    var lowFullscreen by remember { mutableStateOf(false) }
    var lowInput by remember { mutableStateOf(false) }
    val lowImage = rememberContinuousPreviewImage(lowState.frame) { decodePreviewBitmap(it, 2048) }
    DisposableEffect(lowPreview) { onDispose { lowPreview.clear() } }
    LaunchedEffect(lifecycleState, state.connected, lowSupported) {
        if (!lifecycleState.isAtLeast(Lifecycle.State.RESUMED) || !state.connected || !lowSupported) {
            lowPreview.clear()
        }
    }
    LaunchedEffect(lowState.running) { if (!lowState.running) lowFullscreen = false }
    LaunchedEffect(lowFullscreen) { if (!lowFullscreen) lowInput = false }
    val canCapture = state.connected && !state.busy && "device.screenshot" in state.tools
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var awaitingSaveLocation by rememberSaveable { mutableStateOf(false) }
    var writingScreenshot by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    val saving = awaitingSaveLocation || writingScreenshot
    val decodeError = "截图无法解码，请重新获取。".takeIf { decoded?.isFailure == true }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        awaitingSaveLocation = false
        val png = model.screenshots.takeExport()
        if (uri != null && png != null) {
            writingScreenshot = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { checkNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(png) } }
                    message = "截图已保存"
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { message = "无法保存截图" }
                finally { writingScreenshot = false }
            }
        }
    }
    var remoteVisible by rememberSaveable { mutableStateOf(false) }
    var showResults by rememberSaveable { mutableStateOf(false) }
    val remoteState = rememberSaveableStateHolder()
    androidx.activity.compose.BackHandler(fullscreen) { onFullscreen(false) }
    if(showResults) AlertDialog(onDismissRequest={showResults=false}, title={Text("执行结果")},
        text={ androidx.compose.foundation.text.selection.SelectionContainer {
            Text(state.output, Modifier.heightIn(max=RemoteDimensions.ManagementDialogHeight).then(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())))
        } }, confirmButton={TextButton({showResults=false}) {Text("关闭")}})
    BoxWithConstraints(Modifier.fillMaxSize().background(if (fullscreen) MirrorOverlayStyle.Canvas else Color.Transparent)) {
        val viewportHeight = maxHeight
    ScreenshotPanel(decoded?.getOrNull(), screenshot.loading, canCapture,
        screenshot.error ?: decodeError ?: message,
        onCapture = { message = null; model.screenshots.refresh(canCapture) },
        onSave = {
            if (!awaitingSaveLocation && !writingScreenshot && !sharing) {
                model.screenshots.prepareExport()
                awaitingSaveLocation = true
                message = null
                try {
                    save.launch("airc-screenshot-${System.currentTimeMillis()}.png")
                } catch (_: RuntimeException) {
                    awaitingSaveLocation = false
                    model.screenshots.takeExport()
                    message = "无法打开保存窗口"
                }
            }
        },
        onShare = {
            val png = screenshot.png
            if (png != null && !awaitingSaveLocation && !writingScreenshot && !sharing) {
                sharing = true
                message = null
                scope.launch {
                    try {
                        val uri = withContext(Dispatchers.IO) { screenshotShareMutex.withLock {
                            val directory = File(context.cacheDir, "screenshots").apply { mkdirs() }
                            // Keep each granted URI stable; bound the app-private share cache.
                            directory.listFiles()?.sortedByDescending { it.lastModified() }?.drop(7)?.forEach { check(it.delete()) { "无法清理截图分享缓存" } }
                            val file = File.createTempFile("screenshot-", ".png", directory); file.writeBytes(png)
                            FileProvider.getUriForFile(context, "${context.packageName}.screenshots", file)
                        } }
                        val intent = Intent(Intent.ACTION_SEND).apply { type = "image/png"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        context.startActivity(Intent.createChooser(intent, "分享截图"))
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { message = "无法分享截图" }
                    finally { sharing = false }
                }
            }
        }, preview = {
            // Keep the same composition and native view ancestors across fullscreen changes.
            Surface(color=if (fullscreen) Color.Transparent else RemoteColors.Surface, shape=MaterialTheme.shapes.small) {
                Box(Modifier.padding(if(fullscreen) 0.dp else 16.dp)) {
                    MirrorOverlayTheme(fullscreen) {
                        AndroidScreenMirror(state, model, fullscreen, onFullscreen,
                            modifier=if(fullscreen) Modifier.height(viewportHeight) else Modifier,
                            onRemote={remoteVisible=!remoteVisible}, remoteVisible=remoteVisible,
                            streamEnabled = !lowState.running && !lowState.stopping)
                    }
                }
            }
            if (!fullscreen && lowSupported &&
                (mirrorState is ScrcpyState.Failed || lowState.running || lowState.stopping || lowState.frame != null)) {
                ScreenPreviewPanel(
                    lowState, lowImage, lowAvailable && mirrorState is ScrcpyState.Failed,
                    onStart = { interval -> lowPreview.start(interval, lowAvailable && model.ascrcpyPreview.state.value is ScrcpyState.Failed) },
                    onStop = lowPreview::stop,
                    onFullscreen = { lowFullscreen = true },
                )
            }
        }, fullscreen=fullscreen, saving = saving, sharing = sharing, scrollState = scrollState)
        if(remoteVisible && !lowFullscreen) remoteState.SaveableStateProvider("floating-remote") {
            MirrorFloatingRemote(state,model,onClose={remoteVisible=false},onResults={showResults=true}, fullscreen=fullscreen)
        }
        if (lowFullscreen) lowImage?.let { frame ->
            Dialog(
                onDismissRequest = { lowFullscreen = false },
                properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) {
                FullscreenScreenPreview(
                    frame, onExit = { lowFullscreen = false }, onStop = lowPreview::stop,
                    onTvInput = { lowInput = true }, tvInputEnabled = state.connected && !state.busy,
                    remoteVisible = remoteVisible, onToggleRemote = { remoteVisible = !remoteVisible },
                ) {
                    if (remoteVisible) remoteState.SaveableStateProvider("floating-remote") {
                        MirrorFloatingRemote(state, model, onClose = { remoteVisible = false }, onResults = { showResults = true }, fullscreen = true)
                    }
                }
            }
            if (lowInput) ManagementDialog("电视输入", "low-preview-tv-input", { lowInput = false }, grouped = true) {
                TvInputPanel(state, model)
            }
        }
    }
}
