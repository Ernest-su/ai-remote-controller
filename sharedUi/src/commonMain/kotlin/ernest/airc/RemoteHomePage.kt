package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun visibleRemoteFeedback(feedback: RemoteFeedback): String? {
    var visible by remember(feedback) { mutableStateOf(feedback.remainingVisibleMillis() > 0L) }
    LaunchedEffect(feedback) {
        val remaining = feedback.remainingVisibleMillis()
        if (remaining > 0) delay(remaining)
        visible = false
    }
    return feedback.text.takeIf { visible }
}

@Composable
fun RemoteHomePage(
    imeVisible: Boolean,
    minimumControlsHeight: Dp,
    controlsPadding: Dp,
    controls: @Composable ColumnScope.(Dp) -> Unit,
    input: @Composable ColumnScope.() -> Unit,
    shortcuts: @Composable ColumnScope.() -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val outer = RemoteDimensions.OuterPadding
    Box(
        modifier.fillMaxSize().testTag("remote-page").padding(
            start = outer, end = outer, top = outer, bottom = if (imeVisible) 0.dp else outer,
        ),
        contentAlignment = Alignment.TopCenter,
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = RemoteColors.Fill,
            modifier = Modifier.widthIn(max = RemoteDimensions.Width).fillMaxSize(),
        ) {
            Column(Modifier.fillMaxSize()) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val controlsWidth = maxWidth
                    val controlsHeight = maxOf(maxHeight, minimumControlsHeight)
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Column(
                            Modifier.height(controlsHeight).fillMaxWidth().padding(
                                start = controlsPadding, end = controlsPadding,
                                top = RemoteDimensions.VerticalPadding, bottom = 8.dp,
                            ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) { controls(controlsWidth) }
                        shortcuts()
                    }
                }
                input()
            }
        }
    }
}

@Composable
fun StandardMobileRemotePage(
    connected: Boolean,
    volume: RemoteVolume?,
    volumeSetting: Boolean,
    setVolume: (Float) -> Unit,
    playback: String,
    feedback: String?,
    feedbackLabel: String,
    feedbackError: Boolean,
    connectionProgress: String?,
    showResults: () -> Unit,
    sendKey: (String) -> Unit,
    layout: RemoteLayout,
    openApp: (String) -> Unit,
    screenOn: Boolean?,
    screenBusy: Boolean,
    toggleScreen: () -> Unit,
    volumeKeysAvailable: Boolean,
    volumeSliderAvailable: Boolean,
    input: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    applyImePadding: Boolean = false,
) {
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    val fontGrowth = density.fontScale.coerceAtLeast(1f) - 1f
    val horizontal = Modifier.padding(horizontal = RemoteDimensions.CompactInnerPadding)
    RemoteHomePage(
        imeVisible = imeVisible,
        minimumControlsHeight = RemoteDimensions.CompactControlsHeight + RemoteDimensions.CompactFontHeightGrowth * fontGrowth,
        controlsPadding = 0.dp,
        modifier = if (applyImePadding) modifier.imePadding() else modifier,
        controls = { width ->
            RemotePowerVolumeControls(
                volume.takeIf { volumeSliderAvailable }, connected && volumeSliderAvailable, volumeSetting, setVolume,
                compact = true, stepButtons = width >= RemoteDimensions.VolumeStepButtonsMinWidth,
                modifier = Modifier.testTag("remote-power-volume"),
                screenButton = {
                    IconButton(
                        toggleScreen, enabled = connected && screenOn != null && !screenBusy,
                        modifier = Modifier.size(48.dp).mirrorControlBacking(),
                    ) {
                        val showScreen = screenOn == false
                        MobileRemoteControlIcon(
                            if (showScreen) "screen_on" else "screen_off",
                            if (showScreen) "打开屏幕" else "关闭屏幕",
                        )
                    }
                },
                powerButton = {
                    MobileRemoteControlKey("power", "电源", connected, 48.dp, sendKey)
                },
                volumeKey = { key, label ->
                    MediaVolumeKey(key, label, connected && volumeKeysAvailable && !volumeSetting, sendKey)
                },
            )
            RemoteStatusControls(
                modifier = Modifier.weight(1f).then(horizontal),
                playback = playback, feedback = feedback, feedbackLabel = feedbackLabel, feedbackError = feedbackError,
                connectionProgress = connectionProgress, openResults = showResults,
                mediaKey = { key, label -> MobileRemoteControlKey(key, label, connected, 52.dp, sendKey) },
            )
            RemoteDirectionPad(connected, sendKey) { key, label ->
                MobileRemoteControlIcon(key, label, size = 28.dp)
            }
            RemoteNavigationControls(horizontal) { key, label ->
                MobileRemoteControlKey(key, label, connected, 58.dp, sendKey)
            }
        },
        input = {
            input(Modifier.fillMaxWidth().mirrorControlBacking(MaterialTheme.shapes.small).padding(
                start = RemoteDimensions.CompactInnerPadding,
                end = RemoteDimensions.CompactInnerPadding,
                bottom = if (imeVisible) 8.dp else RemoteDimensions.VerticalPadding,
            ))
        },
        shortcuts = {
            if (layout.shortcuts.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().padding(RemoteDimensions.InnerPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RemoteShortcutKeys(layout, connected, sendKey, openApp)
                }
            }
        },
    )
}

@Composable
fun RemotePowerVolumeControls(
    volume: RemoteVolume?, connected: Boolean, setting: Boolean, onSetVolume: (Float) -> Unit,
    compact: Boolean, stepButtons: Boolean, modifier: Modifier = Modifier,
    screenButton: @Composable () -> Unit, powerButton: @Composable () -> Unit,
    volumeKey: @Composable (key: String, label: String) -> Unit,
) {
    val volumeControls: @Composable RowScope.() -> Unit = {
        volumeKey("mute", "静音")
        if (stepButtons) volumeKey("volume_down", "音量 −")
        RemoteVolumeSlider(volume, connected, onSetVolume, Modifier.weight(1f), setting = setting)
        if (stepButtons) volumeKey("volume_up", "音量 +")
    }
    if (compact) {
        Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            screenButton()
            volumeControls()
            powerButton()
        }
    } else {
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                screenButton()
                powerButton()
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, content = volumeControls)
        }
    }
}

@Composable
fun RemoteStatusControls(
    modifier: Modifier = Modifier,
    playback: String,
    feedback: String?,
    feedbackLabel: String,
    feedbackError: Boolean,
    connectionProgress: String? = null,
    openResults: () -> Unit,
    mediaKey: @Composable (key: String, label: String) -> Unit,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = RemoteColors.Surface,
                modifier = Modifier.fillMaxWidth().testTag("remote-status"),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val heading = when {
                        feedback != null -> feedbackLabel
                        connectionProgress != null -> "连接状态"
                        else -> "播放状态"
                    }
                    val tag = when {
                        feedback != null -> "remote-feedback"
                        connectionProgress != null -> "remote-connection-progress"
                        else -> "remote-playback"
                    }
                    Text(
                        heading, style = MaterialTheme.typography.bodySmall,
                        color = if (feedback != null && feedbackError) RemoteColors.Warning else RemoteColors.Secondary,
                    )
                    Text(feedback ?: connectionProgress ?: playback, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag(tag))
                    if (feedback != null) {
                        TextButton(openResults, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("查看执行结果", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        if (feedback == null) {
            Row(Modifier.fillMaxWidth().testTag("remote-media-controls"), horizontalArrangement = Arrangement.SpaceEvenly) {
                mediaKey("media_previous", "上一曲")
                mediaKey("play_pause", "播放 / 暂停")
                mediaKey("media_next", "下一曲")
            }
        }
    }
}

@Composable
fun RemoteNavigationControls(
    modifier: Modifier = Modifier,
    key: @Composable (code: String, label: String) -> Unit,
) {
    Row(modifier.fillMaxWidth().testTag("remote-navigation-controls"), horizontalArrangement = Arrangement.SpaceEvenly) {
        key("back", "返回")
        key("home", "主页")
        key("menu", "设备菜单")
    }
}

@Composable
fun RemoteTextModelHint() {
    Text(
        "文字指令需先配置模型",
        color = RemoteColors.Secondary,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.testTag("remote-model-required"),
    )
}

@Composable
fun RowScope.RemoteTextInput(
    draft: String,
    onDraftChange: (String) -> Unit,
    canSend: Boolean,
    onSend: () -> Unit,
    placeholder: String = "输入文字指令",
    sendIcon: @Composable () -> Unit,
) {
    val enabled = canSend && draft.isNotBlank()
    OutlinedTextField(
        draft, onDraftChange,
        modifier = Modifier.weight(1f).testTag("remote-command-input"),
        placeholder = { Text(placeholder, style = MaterialTheme.typography.bodyMedium) },
        minLines = 1, maxLines = 3, textStyle = MaterialTheme.typography.bodyMedium,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { if (enabled) onSend() }),
    )
    FilledIconButton(
        onSend, enabled = enabled, modifier = Modifier.size(48.dp).testTag("remote-send-command"),
        colors = if (LocalMirrorOverlay.current) IconButtonDefaults.filledIconButtonColors(
            containerColor = RemoteColors.Surface, contentColor = RemoteColors.Text,
            disabledContainerColor = RemoteColors.Surface, disabledContentColor = RemoteColors.Disabled,
        ) else IconButtonDefaults.filledIconButtonColors(),
        content = sendIcon,
    )
}
