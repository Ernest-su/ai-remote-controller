package ernest.airc

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
fun RemoteConnectionBadge(
    connected: Boolean,
    connecting: Boolean,
    deviceName: String,
    active: Boolean = true,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val status = if (connected) "已连接" else if (connecting) "连接中" else "未连接"
    val description = if ((connected || connecting) && deviceName.isNotBlank()) "$status，$deviceName，管理设备" else "$status，管理设备"
    val statusColor = if (connected) RemoteColors.Brand else RemoteColors.Warning
    if (compact) {
        IconButton(onClick, Modifier.size(48.dp).testTag("device-status").semantics { contentDescription = description }) {
            Box(Modifier.size(24.dp)) {
                Icon(ManagementIcons.Device, null, tint = RemoteColors.Action)
                Box(Modifier.align(Alignment.TopEnd).size(RemoteDimensions.ConnectionStatusDot)
                    .background(statusColor, CircleShape))
            }
        }
        return
    }
    var showName by remember(connected, connecting, deviceName) { mutableStateOf(false) }
    LaunchedEffect(connected, connecting, deviceName, active) {
        showName = false
        if (active && (connected || connecting) && deviceName.isNotBlank()) {
            while (true) {
                delay(RemoteDimensions.ConnectionLabelIntervalMillis)
                showName = !showName
            }
        }
    }
    val text = if ((connected || connecting) && showName && deviceName.isNotBlank()) deviceName else status
    Row(Modifier.width(RemoteDimensions.ConnectionBadgeWidth).heightIn(min = 48.dp).testTag("device-status")
        .clickable(role = Role.Button, onClickLabel = "管理设备", onClick = onClick)
        .semantics { contentDescription = description }
        .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
        Box(Modifier.size(RemoteDimensions.ConnectionStatusDot).background(statusColor, CircleShape))
        Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
