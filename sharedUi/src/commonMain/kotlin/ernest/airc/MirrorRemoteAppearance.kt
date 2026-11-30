package ernest.airc

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
fun FloatingRemoteSettings(transparency: Int, onChange: (Int) -> Unit) {
    val bounded = transparency.coerceIn(RemoteDimensions.FloatingRemoteMinTransparency, RemoteDimensions.FloatingRemoteMaxTransparency)
    Panel {
        SectionTitle("悬浮遥控")
        Row(Modifier.fillMaxWidth()) {
            Text("透明度", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text("$bounded%", color = RemoteColors.Secondary)
        }
        Slider(value = bounded.toFloat(), onValueChange = { onChange(it.toInt()) },
            valueRange = RemoteDimensions.FloatingRemoteMinTransparency.toFloat()..RemoteDimensions.FloatingRemoteMaxTransparency.toFloat(),
            steps = (RemoteDimensions.FloatingRemoteMaxTransparency - RemoteDimensions.FloatingRemoteMinTransparency) / RemoteDimensions.FloatingRemoteTransparencyStep - 1,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .testTag("floating-remote-transparency").semantics { contentDescription = "悬浮遥控透明度" })
        Text("数值越大越透明。闲置5秒自动淡化，触摸恢复；拖动至边缘附近后松手可吸附。",
            style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary)
    }
}

@Composable
fun Modifier.floatingRemoteAppearance(transparency: Int, active: Boolean, dragging: Boolean = false): Modifier {
    var interaction by remember { mutableLongStateOf(0L) }
    var touching by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var idle by remember { mutableStateOf(false) }
    LaunchedEffect(interaction, touching, dragging, editing, active) {
        idle = false
        if (active && !touching && !dragging && !editing) {
            delay(RemoteDimensions.FloatingRemoteIdleDelayMillis)
            idle = true
        }
    }
    val bounded = transparency.coerceIn(RemoteDimensions.FloatingRemoteMinTransparency, RemoteDimensions.FloatingRemoteMaxTransparency)
    val baseOpacity = 1f - bounded / 100f
    val opacity by animateFloatAsState(
        if (idle) baseOpacity * RemoteDimensions.FloatingRemoteIdleOpacityFactor else baseOpacity,
        tween(if (idle) RemoteDimensions.FloatingRemoteFadeMillis else 0),
        label = "floating-remote-opacity",
    )
    return graphicsLayer { alpha = opacity }
        .semantics { stateDescription = if (idle) "闲置淡化" else "操作中" }
        .onFocusChanged { editing = it.hasFocus }.focusGroup()
        .pointerInput(Unit) {
            try {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        interaction++
                        idle = false
                        touching = event.changes.any { it.pressed }
                    }
                }
            } finally {
                touching = false
            }
        }
}
