package ernest.airc

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

@Composable
fun DeviceInformationPage(
    device: RememberedDevice?,
    connected: Boolean,
    version: String?,
    permission: String,
    connectedName: String?,
    connectedId: String?,
    connectedHost: String?,
    connectedPort: Int?,
    tools: List<String>,
    observation: SystemObservationState,
    actions: SystemActionState,
    canRefresh: Boolean,
    canRunSystemAction: Boolean,
    systemActionTargetName: String?,
    hardware: DeviceInfo?,
    hardwareLoading: Boolean,
    hardwareError: String?,
    refreshObservation: () -> Unit,
    prepareAction: (String) -> Unit,
    confirmAction: (Boolean) -> Unit,
    refreshHardware: () -> Unit,
) = PageContent(Modifier.testTag("device-info-page")) {
    if ("device.system_state" in tools) {
        SystemObservationPanel(observation, canRefresh, refreshObservation)
    }
    CurrentDevicePanel(device, connected, version, permission, connectedName, connectedId, connectedHost, connectedPort)
    if ("device.system_action" in tools || actions.requiresVerification) {
        SystemActionPanel(actions, canRunSystemAction, systemActionTargetName ?: "未知设备",
            prepareAction, confirmAction)
    }
    DeviceHardwarePanel(hardware, canRefresh, hardwareLoading, hardwareError, refreshHardware)
}

@Composable
fun CurrentDevicePanel(
    device: RememberedDevice?,
    connected: Boolean,
    version: String?,
    permission: String,
    connectedName: String? = null,
    connectedId: String? = null,
    connectedHost: String? = null,
    connectedPort: Int? = null,
) = Panel {
    SectionTitle("当前设备")
    InfoRow("设备名称", device?.visibleName ?: connectedName ?: "尚未选择设备")
    InfoRow("连接状态", if (connected) "已连接" else "未连接")
    InfoRow("服务版本", version ?: "未知")
    InfoRow("运行权限", permission)
    if (device != null || connectedHost != null || connectedPort != null) {
        InfoRow("设备地址", connectedHost ?: device?.host ?: "未知")
        InfoRow("遥控服务端口", (connectedPort ?: device?.runtimePort)?.toString() ?: "未知")
    }
    (device?.id ?: connectedId)?.let { InfoRow("设备 ID", it) }
}

@Composable
fun DeviceHardwarePanel(
    info: DeviceInfo?,
    canRefresh: Boolean,
    loading: Boolean,
    error: String?,
    refresh: () -> Unit,
) {
    Panel {
        SectionTitle("系统与硬件", "查询目标设备实际信息；不可用字段显示未知。")
        ActionButton(if (loading) "正在查询…" else "刷新设备信息",
            canRefresh && !loading, refresh)
        error?.let { Text(it, color = RemoteColors.Warning) }
        info?.let { device ->
            InfoRow("制造商", device.manufacturer ?: "未知")
            InfoRow("型号", device.model ?: "未知")
            InfoRow("Android 版本", device.androidRelease ?: "未知")
            InfoRow("SDK", device.sdk?.toString() ?: "未知")
            InfoRow("ABI", device.abis?.joinToString() ?: "未知")
            InfoRow("有效屏幕尺寸", device.screen?.let { "${it.width} × ${it.height} px" } ?: "未知")
            InfoRow("数据存储总量", device.storage?.totalBytes?.let(::managementFileSize) ?: "未知")
            InfoRow("数据存储已用", device.storage?.usedBytes?.let(::managementFileSize) ?: "未知")
            InfoRow("数据存储可用", device.storage?.availableBytes?.let(::managementFileSize) ?: "未知")
        } ?: Text(if (canRefresh) "点击刷新查询系统与硬件信息。" else "连接设备后可刷新系统与硬件信息。", color = RemoteColors.Secondary)
    }
}
