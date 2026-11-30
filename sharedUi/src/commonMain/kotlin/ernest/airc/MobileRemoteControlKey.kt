package ernest.airc

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun MobileRemoteControlKey(
    key: String, label: String, enabled: Boolean, size: Dp, send: (String) -> Unit,
) {
    if (key == "power") {
        IconButton(
            { send(key) }, enabled = enabled,
            modifier = Modifier.size(size).then(
                if (LocalMirrorOverlay.current) Modifier.mirrorControlBacking()
                else Modifier.background(RemoteColors.Surface, CircleShape),
            ),
        ) {
            MobileRemoteControlIcon(key, label, if (enabled) RemoteColors.Warning else RemoteColors.Disabled)
        }
        return
    }
    Box(
        Modifier.remoteKeyInput(key, enabled) { send(key) }
            .semantics(mergeDescendants = true) { contentDescription = label }
            .padding(4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(size).then(
                if (LocalMirrorOverlay.current) Modifier.mirrorControlBacking()
                else Modifier.background(RemoteColors.Surface, CircleShape),
            ),
            contentAlignment = Alignment.Center,
        ) {
            MobileRemoteControlIcon(key, null, if (enabled) RemoteColors.Text else RemoteColors.Disabled)
        }
    }
}

@Composable
fun MobileRemoteControlIcon(
    key: String, label: String?, color: Color = LocalContentColor.current, size: Dp = 24.dp,
) {
    val pathData = when (key) {
        "power" -> "M12,3 L12,11 M6.4,5.5 A8,8 0,1 0,17.6 5.5"
        "screen_on" -> "M4,4 L20,4 Q21,4 21,5 L21,17 Q21,18 20,18 L4,18 Q3,18 3,17 L3,5 Q3,4 4,4 M12,18 L12,22 M8,22 L16,22"
        "screen_off" -> "M3,3 L21,21 M8,4 L20,4 Q21,4 21,5 L21,15 M16,18 L4,18 Q3,18 3,17 L3,7 M12,18 L12,22 M8,22 L16,22"
        "mute" -> "M4,9h4l5,-4v14l-5,-4H4z M16,10l4,4 M20,10l-4,4"
        "volume_down" -> "M4,9h4l5,-4v14l-5,-4H4z M16,12h5"
        "volume_up" -> "M4,9h4l5,-4v14l-5,-4H4z M16,12h5 M18.5,9.5v5"
        "media_previous" -> "M6,5v14 M18,5L8,12l10,7z"
        "play_pause" -> "M4,5v14l9,-7z M17,5v14 M21,5v14"
        "media_next" -> "M18,5v14 M6,5l10,7l-10,7z"
        "up" -> "M6,15l6,-6l6,6"
        "down" -> "M6,9l6,6l6,-6"
        "left" -> "M15,6l-6,6l6,6"
        "right" -> "M9,6l6,6l-6,6"
        "back" -> "M15,5L8,12l7,7"
        "home" -> "M3,10l9,-7l9,7 M5,9v11h5v-6h4v6h5V9"
        "menu" -> "M5,6h14 M5,12h14 M5,18h14"
        "delete" -> "M9,6h12v12H9l-7,-6z M13,9l5,6 M18,9l-5,6"
        "enter" -> "M20,5v9H5 M10,9l-5,5 5,5"
        "send" -> "M3,3 L21,12 L3,21 L6,12 Z M6,12 L21,12"
        else -> return
    }
    val path = remember(pathData) { PathParser().parsePathString(pathData).toPath() }
    val description = if (label == null) Modifier else Modifier.semantics { contentDescription = label }
    Canvas(Modifier.size(size).then(description)) {
        val factor = this.size.width / 24f
        val width = if (key == "power") 2f else 1.7f
        scale(factor, factor, pivot = Offset.Zero) {
            drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
