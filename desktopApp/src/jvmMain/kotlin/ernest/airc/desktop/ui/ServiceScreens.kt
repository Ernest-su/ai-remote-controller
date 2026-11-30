package ernest.airc.desktop

import ernest.airc.*
import androidx.compose.material3.*
import androidx.compose.runtime.*

@Composable
fun DesktopServices(state: DesktopState, controller: DesktopController) {
    val serial = state.serial
    ServiceManagementPage(
        state.version, serial != null && !state.busy, state.output, "构建 / 部署项目服务",
        deploy = { serial?.let { controller.deploy(it, state.runtimePort) } },
        query = { controller.service("status") },
        restart = { controller.service("restart") },
        stop = { controller.service("stop") },
    )
}

@Composable
fun DesktopPermissions(state: DesktopState, controller: DesktopController) =
    RuntimePermissionsPage(
        runtimePermissionLabel(state.uid), state.preferRoot, !state.busy, controller::setPreferRoot,
        note = null,
        description = "下次构建或部署时检测 root，不可用时回退到 shell。",
    )

@Composable
fun DesktopHelp() {
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    ProjectHelp({ uri.openUri(ProjectLinks.DOCUMENTATION) }) {
        Panel {
            SectionTitle("桌面测试工具")
            Text("右上角进入设备页，刷新并选择宿主机 adb 已授权设备，或直接连接局域网服务。")
            Text("首次部署需从项目目录启动，并具备项目 Rust/Android NDK 构建环境。桌面不会自动修改目标调试设置。")
            Text("左上角打开三列功能网格。Escape 和顶部返回遵循相同路径，文本草稿切页后保留。")
            Text("模型配置、列表缓存保存在当前桌面用户的私有目录；与手机配置分别保存。只有点击更新按钮才同步到目标。")
            Text("日常遥控直接调用目标工具；文字任务在目标二进制中调用模型。仅用于可信局域网。")
        }
    }
}
