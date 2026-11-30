package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
fun RemoteHapticSettings(enabled: Boolean, onEnabledChange: (Boolean) -> Unit) {
    Panel {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("remote-key-haptics")
            .toggleable(value = enabled, role = Role.Switch, onValueChange = onEnabledChange)
            .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("遥控按键震动反馈", style = MaterialTheme.typography.bodyLarge)
                Text("点按短震，长按持续弱震", style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary)
            }
            Switch(checked = enabled, onCheckedChange = null)
        }
    }
}
