package ernest.airc

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

@Composable
fun RemoteVoiceInput(
    controller: VoiceSessionController,
    canRecord: Boolean,
    begin: () -> Long?,
    modifier: Modifier = Modifier,
    textInput: @Composable (Modifier) -> Unit,
) {
    val state by controller.state.collectAsState()
    var voiceMode by rememberSaveable { mutableStateOf(false) }
    val onBegin by rememberUpdatedState(begin)
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(state.fallbackToText) { if (state.fallbackToText) voiceMode = false }
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(
                onClick = {
                    controller.cancel()
                    focus.clearFocus()
                    keyboard?.hide()
                    voiceMode = !voiceMode
                },
                modifier = Modifier.size(48.dp).semantics {
                    contentDescription = if (voiceMode) "切换为文字输入" else "切换为语音输入"
                },
            ) { VoiceModeIcon(voiceMode) }
            if (voiceMode) {
                VoicePressButton(controller, state, canRecord, { onBegin() }, Modifier.weight(1f))
            } else textInput(Modifier.weight(1f))
        }
        state.notice?.let {
            Text(it, color = RemoteColors.Warning, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}

@Composable
private fun VoicePressButton(
    controller: VoiceSessionController,
    state: VoiceSessionState,
    enabled: Boolean,
    begin: () -> Long?,
    modifier: Modifier,
) {
    val latestBegin by rememberUpdatedState(begin)
    var keyboardToken by remember { mutableStateOf<Long?>(null) }
    var accessibilityToken by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(state.phase) {
        if (state.phase == VoicePhase.IDLE) accessibilityToken = null
    }
    val label = when (state.phase) {
        VoicePhase.IDLE -> "按住说话"
        VoicePhase.PERMISSION -> "正在检查麦克风权限…"
        VoicePhase.PREPARING -> "准备中…松开结束，滑出取消"
        VoicePhase.RECORDING -> "录音 ${state.seconds} 秒 · 滑出取消"
        VoicePhase.DRAINING -> "正在发送剩余语音…"
        VoicePhase.CLEANING -> "正在结束语音…"
    }
    val color = if (enabled) RemoteColors.Action else RemoteColors.Disabled
    Row(modifier.heightIn(min = 48.dp)
        .background(RemoteColors.ActionContainer, MaterialTheme.shapes.small)
        .testTag("remote-voice-press")
        .semantics {
            role = Role.Button
            contentDescription = "按住说话"
            stateDescription = label
            if (!enabled) disabled()
            onClick(label = if (accessibilityToken != null) "结束说话" else "开始说话") {
                if (!enabled) false else {
                    val token = accessibilityToken
                    if (token == null) accessibilityToken = latestBegin()
                    else { controller.release(token); accessibilityToken = null }
                    true
                }
            }
        }
        .onFocusChanged { if (!it.isFocused) { keyboardToken?.let { token -> controller.cancel(token, includePermission = false) }; keyboardToken = null } }
        .onKeyEvent { event ->
            if (!enabled || event.key !in listOf(Key.Enter, Key.Spacebar, Key.DirectionCenter)) false
            else {
                if (event.type == KeyEventType.KeyDown && keyboardToken == null) keyboardToken = latestBegin()
                if (event.type == KeyEventType.KeyUp) { keyboardToken?.let(controller::release); keyboardToken = null }
                true
            }
        }.focusable(enabled)
        .pointerInput(enabled, controller) {
            if (enabled) detectTapGestures(onPress = {
                val token = latestBegin() ?: return@detectTapGestures
                var released = false
                try { released = tryAwaitRelease() } finally {
                    if (released) controller.release(token) else controller.cancel(token, includePermission = false)
                }
            })
        }.padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { Text(label, color = color, style = MaterialTheme.typography.bodyMedium) }
}

@Composable
private fun VoiceModeIcon(keyboard: Boolean) {
    val color = RemoteColors.Text
    Canvas(Modifier.size(24.dp)) {
        val unit = size.width / 24f
        fun point(x: Int, y: Int) = Offset(x * unit, y * unit)
        if (keyboard) {
            drawRoundRect(color, point(2, 5), Size(20 * unit, 14 * unit), CornerRadius(2 * unit), style = Stroke(1.6f * unit))
            for (column in 0..3) {
                drawCircle(color, unit, point(6 + 4 * column, 9))
                drawCircle(color, unit, point(6 + 4 * column, 12))
            }
            drawLine(color, point(7, 16), point(17, 16), 1.6f * unit)
        } else {
            drawRoundRect(color, point(9, 3), Size(6 * unit, 12 * unit), CornerRadius(3 * unit))
            drawArc(color, 0f, 180f, false, point(6, 6), Size(12 * unit, 12 * unit), style = Stroke(1.6f * unit))
            drawLine(color, point(12, 18), point(12, 22), 1.6f * unit)
            drawLine(color, point(9, 22), point(15, 22), 1.6f * unit)
        }
    }
}

@Composable
fun RemoteVoiceSettings(receiver: VoiceReceiver, save: (VoiceReceiver) -> Unit) {
    var packageName by rememberSaveable(receiver) { mutableStateOf(receiver.packageName) }
    var key by rememberSaveable(receiver) { mutableStateOf(receiver.key) }
    val draft = VoiceReceiver(packageName.trim(), key.trim())
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("语音遥控")
        androidx.compose.material3.OutlinedTextField(
            packageName, { packageName = it }, Modifier.fillMaxWidth(), label = { Text("接收应用包名") }, singleLine = true,
        )
        androidx.compose.material3.OutlinedTextField(
            key, { key = it }, Modifier.fillMaxWidth(), label = { Text("附加键值（留空不发送）") }, singleLine = true,
        )
        androidx.compose.material3.OutlinedButton(
            onClick = { save(draft) }, enabled = draft != receiver && draft.valid(),
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("保存语音设置") }
        if (!draft.valid()) Text(VoiceFailure.SETTINGS.message, color = RemoteColors.Warning)
    }
}
