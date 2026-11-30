package ernest.airc.desktop

import ernest.airc.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
fun DesktopRemoteScreen(state: DesktopState, model: DesktopController, showResults: () -> Unit) {
    var draft by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit() {
        if (model.text(draft)) {
            draft = ""
            focus.clearFocus()
            keyboard?.hide()
        }
    }
    var feedbackVisible by remember { mutableStateOf(state.feedback.remainingVisibleMillis() > 0L) }
    LaunchedEffect(state.feedback.revision) {
        val remaining = state.feedback.remainingVisibleMillis()
        feedbackVisible = remaining > 0L
        if (feedbackVisible) {
            delay(remaining)
            feedbackVisible = false
        }
    }
    val density = LocalDensity.current
    val fontScale = density.fontScale.coerceAtLeast(1f)
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    DesktopRemoteKeyLifecycle(model.remoteKeys)
    CompositionLocalProvider(LocalRemoteKeySender provides model.remoteKeys) {
        RemoteHomePage(
            imeVisible = imeVisible,
            minimumControlsHeight = RemoteDimensions.MinimumControlsHeight * fontScale,
            controlsPadding = RemoteDimensions.InnerPadding,
            controls = {
                val screenOn by model.screenPower.state.collectAsState()
                val screenBusy by model.screenPower.busy.collectAsState()
                val volume by model.remoteVolume.state.collectAsState()
                val volumeSetting by model.remoteVolume.setting.collectAsState()
                RemotePowerVolumeControls(
                    volume, state.connected, volumeSetting, model.remoteVolume::setFraction,
                    compact = false, stepButtons = true,
                    screenButton = {
                        IconButton(model.screenPower::toggle, enabled = state.connected && screenOn != null && !screenBusy,
                            modifier = Modifier.size(48.dp)) {
                            Icon(painterResource(if (screenOn == false) "drawable/ic_screen_on.xml" else "drawable/ic_screen_off.xml"),
                                if (screenOn == false) "打开屏幕" else "关闭屏幕", Modifier.size(24.dp))
                        }
                    },
                    powerButton = {
                        RemoteIconButton({ model.key("power") }, enabled = state.connected, debugName = "power",
                            modifier = Modifier.size(48.dp).background(RemoteColors.Surface, CircleShape)) {
                            Icon(painterResource("drawable/ic_power.xml"), "电源", Modifier.size(24.dp),
                                tint = if (state.connected) RemoteColors.Warning else RemoteColors.Disabled)
                        }
                    },
                ) { key, label ->
                    val icon = when (key) {
                        "mute" -> "drawable/ic_mute.xml"
                        "volume_down" -> "drawable/ic_volume_down.xml"
                        else -> "drawable/ic_volume_up.xml"
                    }
                    RemoteIconButton({ model.key(key) }, enabled = state.connected, debugName = key) { Icon(painterResource(icon), label) }
                }
                RemoteStatusControls(
                    modifier = Modifier.weight(1f),
                    playback = state.media,
                    feedback = state.feedback.text.takeIf { feedbackVisible },
                    feedbackLabel = state.feedback.phase.label,
                    feedbackError = state.feedback.phase == FeedbackPhase.ERROR,
                    openResults = showResults,
                ) { key, label ->
                    val icon = when (key) {
                        "media_previous" -> "drawable/ic_previous.xml"
                        "play_pause" -> "drawable/ic_play_pause.xml"
                        else -> "drawable/ic_next.xml"
                    }
                    RemoteKey(icon, label, state.connected, size = 52.dp, key = key) { model.key(key) }
                }
                RemoteDirectionPad(state.connected, { model.key(it) }) { key, label ->
                    Icon(painterResource("drawable/ic_${key}.xml"), label, Modifier.size(28.dp))
                }
                RemoteNavigationControls(Modifier) { key, label ->
                    val icon = when (key) {
                        "back" -> "drawable/ic_back.xml"
                        "home" -> "drawable/ic_home.xml"
                        else -> "drawable/ic_device_menu.xml"
                    }
                    RemoteKey(icon, label, state.connected, size = 58.dp, key = key) { model.key(key) }
                }
            },
            input = {
                Row(Modifier.fillMaxWidth().padding(start = RemoteDimensions.InnerPadding, end = RemoteDimensions.InnerPadding, bottom = if (imeVisible) 8.dp else RemoteDimensions.VerticalPadding).testTag("remote-text-controls"), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RemoteModelAvailability(state.modelConfigured) {
                        RemoteTextInput(draft, { draft = it }, state.connected && !state.submitting, ::submit) {
                            Icon(painterResource("drawable/ic_send.xml"), "发送文字指令", Modifier.size(24.dp))
                        }
                    }
                }
            },
        )
    }
}

@Composable
internal fun RemoteKey(icon: String, label: String, enabled: Boolean, tint: Color = RemoteColors.Text, size: androidx.compose.ui.unit.Dp = 48.dp, key: String = label, action: () -> Unit) {
    Column(
        Modifier.widthIn(min = 64.dp).remoteKeyInput(key, enabled, action)
            .semantics(mergeDescendants = true) {}.padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(size).background(RemoteColors.Surface, CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), null, Modifier.size(24.dp), tint = if (enabled) tint else RemoteColors.Disabled)
        }
        Text(label, style = MaterialTheme.typography.bodySmall, color = if (enabled) RemoteColors.Text else RemoteColors.Disabled)
    }
}

@Composable
private fun RemoteIconButton(onClick: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier, debugName: String = "remote-key", content: @Composable () -> Unit) {
    Box(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).remoteKeyInput(debugName, enabled, onClick),
        contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) RemoteColors.Text else RemoteColors.Disabled) { content() }
    }
}

@Composable
internal fun DesktopRemoteKeyLifecycle(sender: RemoteKeySender) {
    val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) { if (!focused) sender.cancelAll() }
    DisposableEffect(sender) { onDispose { sender.cancelAll() } }
}
