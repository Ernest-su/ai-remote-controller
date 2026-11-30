package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
fun ServiceManagementPage(
    version: String?,
    available: Boolean,
    output: String,
    deploymentLabel: String,
    deploy: () -> Unit,
    query: (() -> Unit)? = null,
    restart: (() -> Unit)? = null,
    stop: (() -> Unit)? = null,
    progress: String? = null,
    cancel: (() -> Unit)? = null,
    targetName: String? = null,
    needsAdb: Boolean = false,
    openDevices: (() -> Unit)? = null,
    details: @Composable ColumnScope.() -> Unit = {},
) {
    var confirmStop by remember { mutableStateOf(false) }
    PageContent(Modifier.testTag("service-page")) {
        Panel(Modifier.testTag("manage-service-card")) {
            SectionTitle("管理服务", "安装或更新设备端服务，保持遥控连接可用。")
            InfoRow("服务端版本", version ?: "未连接")
            targetName?.let { InfoRow("目标设备", it) }
            if (needsAdb) Text(
                "请先在设备页通过 ADB 连接目标设备，服务管理需要已授权的 ADB 连接。",
                style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary,
            )
            if (openDevices != null) TextButton(
                openDevices, modifier = Modifier.heightIn(min = 48.dp).testTag("service-open-devices"),
            ) { Text("打开设备页配置 ADB") }
            details()
            ActionButton(deploymentLabel, available, deploy)
            query?.let { ServiceAction("查询状态", available, it) }
            restart?.let { ServiceAction("重启目标服务", available, it) }
            if (stop != null) TextButton(
                { confirmStop = true }, enabled = available,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = RemoteColors.Warning),
            ) { Text("停止目标服务") }
            if (cancel != null) TextButton(cancel, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消操作") }
            if (!progress.isNullOrBlank()) Text(progress, color = RemoteColors.Secondary)
        }
        OperationDetails(output)
    }
    if (confirmStop && stop != null) {
        StopServiceConfirmation(available, { confirmStop = false }) {
            confirmStop = false
            stop()
        }
    }
}

@Composable
fun OnlineServiceReleaseActions(
    canCheck: Boolean,
    message: String,
    onCheck: () -> Unit,
    canInstall: Boolean,
    onInstall: (() -> Unit)?,
    onOpenRepository: () -> Unit,
) {
    TextButton(onCheck, enabled = canCheck, modifier = Modifier.heightIn(min = 48.dp)) {
        Text("检查在线版本")
    }
    if (message.isNotBlank()) Text(message, color = RemoteColors.Secondary)
    if (onInstall != null) {
        TextButton(onInstall, enabled = canInstall, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("安装在线版本")
        }
    }
    TextButton(onOpenRepository, modifier = Modifier.heightIn(min = 48.dp)) {
        Text("GitHub 在线版本", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ServiceAction(label: String, enabled: Boolean, action: () -> Unit) {
    OutlinedButton(
        action, enabled = enabled, shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) { Text(label) }
}

@Composable
fun RuntimePermissionsPage(
    permission: String,
    preferRoot: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
    output: String = "",
    feedback: String = "",
    note: String? = "设置保存在控制手机；root 管理器可能需要在目标设备上批准授权。",
    description: String = "目标支持时使用 root，否则使用普通调试权限。在线且可通过 ADB 管理时会重启服务，离线时将在下次部署应用。",
) = PageContent(Modifier.testTag("permissions-page")) {
    Panel {
        SectionTitle("运行权限")
        ToggleSettingRow(
            "优先使用 root 权限", preferRoot, enabled,
            description = description,
            modifier = Modifier.testTag("prefer-root"), onCheckedChange = onChange,
        )
        HorizontalDivider(color = RemoteColors.Divider)
        if (feedback.isNotBlank()) Text(feedback, color = RemoteColors.Secondary)
        InfoRow("当前运行权限", permission)
        if (note != null) Text(note, style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary)
    }
    OperationDetails(output)
}

fun runtimePermissionLabel(uid: Int?): String = when (uid) {
    0 -> "root"
    2000 -> "ADB shell"
    null -> "未知 / 未连接"
    else -> "UID $uid"
}


fun runtimePermissionResult(preferRoot: Boolean?, uid: Int?): String = when {
    preferRoot == true && uid == 2000 -> "无法获得 root，当前使用 ADB shell 权限"
    preferRoot == false && uid == 0 -> "当前权限仍为 root，请查询目标服务状态"
    else -> "当前运行权限：${runtimePermissionLabel(uid)}"
}
