package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
fun RemoteComfortSwitch(title: String, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(enabled, role = Role.Switch, onValueChange = onChange).padding(16.dp),
    ) {
        Text(title, Modifier.weight(1f))
        Switch(enabled, onCheckedChange = null)
    }
}

@Composable
fun RemoteVolumeKeySettings(enabled: Boolean, onChange: (Boolean) -> Unit) {
    Panel {
        RemoteComfortSwitch("音量键控制被控端", enabled, onChange)
        Text("音量键默认调节被控端媒体音量，支持长按连续调节。仅在已连接的遥控或预览页面生效，离开页面或切后台后停止。", color = RemoteColors.Secondary)
    }
}

@Composable
fun MobileRemoteSettings(
    mode: ThemeMode,
    onModeChange: (ThemeMode) -> Unit,
    editLayout: () -> Unit,
    keepAwake: Boolean,
    onKeepAwakeChange: (Boolean) -> Unit,
    floatingTransparency: Int,
    onFloatingTransparencyChange: (Int) -> Unit,
    platformSettings: @Composable () -> Unit = {},
) = AppearanceSettings(mode, onModeChange) {
    RemoteLayoutSettingsButton(editLayout)
    Panel {
        RemoteComfortSwitch("遥控时保持亮屏", keepAwake, onKeepAwakeChange)
    }
    FloatingRemoteSettings(floatingTransparency, onFloatingTransparencyChange)
    platformSettings()
}
