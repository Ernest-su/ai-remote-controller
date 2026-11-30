package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

object ProjectLinks {
    const val DOCUMENTATION = "https://suqishuo.cn/ai-remote-controller/"
}

@Composable
fun ProjectAbout(version: String, onDocumentation: () -> Unit) = PageContent(Modifier.testTag("about-page")) {
    Panel {
        SectionTitle("AI 遥控")
        InfoRow("版本", version)
        HorizontalDivider(color = RemoteColors.Divider)
        SectionTitle("项目文档（Pages）")
        SelectionContainer { Text(ProjectLinks.DOCUMENTATION, style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary) }
        TextButton(onDocumentation, Modifier.heightIn(min = 48.dp).testTag("about-pages")) { Text("打开 Pages 页面") }
    }
}

@Composable
fun ProjectDocumentation(onOpen: () -> Unit) = Panel {
    SectionTitle("在线帮助")
    Text("项目文档包含快速开始、各项功能说明与常见问题。", style = MaterialTheme.typography.bodyMedium)
    SelectionContainer { Text(ProjectLinks.DOCUMENTATION, style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary) }
    TextButton(onOpen, Modifier.heightIn(min = 48.dp).testTag("help-pages")) { Text("项目文档（Pages）") }
}


@Composable
fun ProjectHelp(onDocumentation: () -> Unit, connectionHelp: @Composable () -> Unit = {}) =
    PageContent(Modifier.testTag("help-page")) {
        ProjectDocumentation(onDocumentation)
        Panel {
            SectionTitle("开始遥控")
            Text("点击右上角的连接状态，连接目标设备。")
            Text("在遥控器使用方向键、确认、返回、主页和音量。")
            Text("点击左上角菜单，在功能网格中打开其他功能。")
        }
        Panel {
            SectionTitle("发送文字指令")
            Text("先在目标设备上配置模型。可在遥控器底部输入指令，也可进入「文字指令」页面编辑。")
        }
        connectionHelp()
    }

@Composable
fun MobileProjectHelp(onDocumentation: () -> Unit) = ProjectHelp(onDocumentation) {
    Panel {
        SectionTitle("连接与服务")
        Text("在设备页使用 TCP ADB 或无线调试部署服务。日常遥控使用局域网服务。服务管理与运行权限切换需要目标 ADB 可访问。")
        Text(
            "仅在可信局域网使用。设备端目前没有登录或交互确认，root 模式下工具会以 root 执行。",
            style = MaterialTheme.typography.bodyMedium,
            color = RemoteColors.Secondary,
        )
    }
}
