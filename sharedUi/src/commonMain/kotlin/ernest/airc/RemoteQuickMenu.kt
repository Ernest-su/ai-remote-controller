package ernest.airc

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
fun RemoteQuickMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onApps: () -> Unit,
    onInput: () -> Unit,
    onRoutines: (() -> Unit)?,
    onEditLayout: () -> Unit,
    label: String = "遥控器更多操作",
) {
    Box {
        IconButton({ onExpandedChange(true) }, Modifier.size(48.dp).testTag("remote-more")) {
            Icon(ManagementIcons.More, label, Modifier.size(24.dp))
        }
        ManagementDropdownMenu(expanded, { onExpandedChange(false) }, Modifier.testTag("remote-quick-menu")) {
            @Composable
            fun item(index: Int, title: String, icon: ImageVector, action: (() -> Unit)?) {
                DropdownMenuItem(
                    text = { Text(title, style = MaterialTheme.typography.bodyLarge) },
                    leadingIcon = { Icon(icon, null, Modifier.size(24.dp),
                        tint = if (action == null) RemoteColors.Disabled else RemoteColors.Action) },
                    enabled = action != null,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("remote-quick-item-$index"),
                    onClick = {
                        onExpandedChange(false)
                        action?.invoke()
                    },
                )
            }
            item(0, "常用应用", ManagementIcons.Apps, onApps)
            item(1, "电视输入", ManagementIcons.File, onInput)
            item(2, "快捷操作", ManagementIcons.Clock, onRoutines)
            item(3, "自定义遥控按键", ManagementIcons.Remote, onEditLayout)
        }
    }
}
