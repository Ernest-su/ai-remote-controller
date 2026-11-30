package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
fun CompactMirrorControls(
    connected: Boolean,
    sendKey: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("compact-mirror-remote").padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        @Composable fun Key(key: String, label: String) {
            Box(Modifier.size(48.dp).mirrorControlBacking().remoteKeyInput(key, connected) { sendKey(key) }, contentAlignment = Alignment.Center) {
                MobileRemoteControlIcon(key, label, if (connected) RemoteColors.Action else RemoteColors.Disabled)
            }
        }
        Row { Key("volume_down", "音量 −"); Key("mute", "静音"); Key("volume_up", "音量 +") }
        Row { Spacer(Modifier.size(48.dp)); Key("up", "向上"); Spacer(Modifier.size(48.dp)) }
        Row { Key("left", "向左")
            Box(Modifier.size(48.dp).mirrorControlBacking().remoteKeyInput("ok", connected) { sendKey("ok") }, contentAlignment = Alignment.Center) { Text("OK", color = if (connected) RemoteColors.Action else RemoteColors.Disabled) }
            Key("right", "向右") }
        Row { Spacer(Modifier.size(48.dp)); Key("down", "向下"); Spacer(Modifier.size(48.dp)) }
        Row { Key("back", "返回"); Key("home", "主页"); Key("menu", "设备菜单") }
        Row { Key("media_previous", "上一曲"); Key("play_pause", "播放 / 暂停"); Key("media_next", "下一曲") }
    }
}
