package ernest.airc

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun RemoteDirectionPad(
    connected: Boolean,
    sendKey: (String) -> Unit,
    directionIcon: @Composable (key: String, label: String) -> Unit,
) {
    val mirror = LocalMirrorOverlay.current
    Box(Modifier.size(RemoteDimensions.Dpad).testTag("remote-dpad")
        .background(RemoteColors.Surface, CircleShape).border(0.5.dp, RemoteColors.Divider, CircleShape)) {
        @Composable
        fun Direction(key: String, label: String, alignment: Alignment, padding: PaddingValues) {
            Box(Modifier.align(alignment).padding(padding).size(60.dp)
                .remoteKeyInput(key, connected) { sendKey(key) }, contentAlignment = Alignment.Center) {
                CompositionLocalProvider(
                    LocalContentColor provides if (connected) RemoteColors.Text else RemoteColors.Disabled,
                ) {
                    directionIcon(key, label)
                }
            }
        }

        Direction("up", "向上", Alignment.TopCenter, PaddingValues(top = 8.dp))
        Direction("down", "向下", Alignment.BottomCenter, PaddingValues(bottom = 8.dp))
        Direction("left", "向左", Alignment.CenterStart, PaddingValues(start = 8.dp))
        Direction("right", "向右", Alignment.CenterEnd, PaddingValues(end = 8.dp))
        val confirmColor = when {
            mirror -> RemoteColors.Fill
            connected -> RemoteColors.Action
            else -> RemoteColors.Disabled
        }
        Box(Modifier.size(RemoteDimensions.Confirm).align(Alignment.Center)
            .background(confirmColor, CircleShape)
            .then(if (mirror) Modifier.border(0.5.dp, RemoteColors.Divider, CircleShape) else Modifier)
            .remoteKeyInput("ok", connected) { sendKey("ok") }, contentAlignment = Alignment.Center) {
            Text("OK", fontSize = 20.sp, color = if (mirror && !connected) RemoteColors.Disabled else RemoteColors.OnAction)
        }
    }
}
