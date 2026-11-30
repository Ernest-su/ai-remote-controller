package ernest.airc

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

@Composable
fun WirelessPairingQrDialog(bitmap: ImageBitmap, cancel: () -> Unit) {
    ManagementDialog("无线调试配对", "wireless-pairing-qr", cancel) {
        Text("在目标设备的无线调试页面扫描配对二维码。")
        Image(
            bitmap, "目标设备扫描此二维码完成配对",
            Modifier.fillMaxWidth().height(260.dp).background(Color.White).padding(20.dp),
            filterQuality = FilterQuality.None,
        )
        TextButton(cancel, Modifier.heightIn(min = 48.dp)) { Text("取消") }
    }
}

@Composable
fun DevicesPage(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    PageContent(modifier.testTag("devices-page"), content = content)

class DeviceConnectionDraft(
    expanded: Boolean = false,
    method: ConnectionMethod? = ConnectionMethod.TCP,
    host: String = "",
    adbPort: String = "5555",
    pairingPort: String = "",
    runtimePort: String = "9876",
    wirelessPort: String = "",
) {
    val expanded = mutableStateOf(expanded)
    val method = mutableStateOf(method)
    val host = mutableStateOf(host)
    val adbPort = mutableStateOf(adbPort)
    val pairingPort = mutableStateOf(pairingPort)
    val runtimePort = mutableStateOf(runtimePort)
    val wirelessPort = mutableStateOf(wirelessPort)

    val diagnosticHost: String
        get() = if (expanded.value && method.value != ConnectionMethod.WIRELESS_QR) host.value else ""

    fun prefillTcp(address: String, debugPort: Int?, servicePort: Int) {
        method.value = ConnectionMethod.TCP
        host.value = address
        debugPort?.let { adbPort.value = it.toString() }
        runtimePort.value = servicePort.toString()
        pairingPort.value = ""
        wirelessPort.value = ""
        expanded.value = true
    }

    fun prefillWirelessPairing(entry: DeviceListEntry): Boolean {
        val target = entry.wirelessEndpoint ?: return false
        method.value = ConnectionMethod.WIRELESS_CODE
        host.value = target.host
        pairingPort.value = ""
        wirelessPort.value = target.port.toString()
        runtimePort.value = (
            entry.service?.port ?: entry.history.firstOrNull()?.runtimePort ?: connectionPortNumber(runtimePort.value) ?: 9876
        ).toString()
        expanded.value = true
        return true
    }

    companion object {
        val Saver = listSaver<DeviceConnectionDraft, Any>(
            save = {
                listOf(it.expanded.value, it.method.value?.name.orEmpty(), it.host.value,
                    it.adbPort.value, it.pairingPort.value, it.runtimePort.value, it.wirelessPort.value)
            },
            restore = {
                DeviceConnectionDraft(
                    expanded = it[0] as Boolean,
                    method = ConnectionMethod.entries.firstOrNull { method -> method.name == it[1] },
                    host = it[2] as String,
                    adbPort = it[3] as String,
                    pairingPort = it[4] as String,
                    runtimePort = it[5] as String,
                    wirelessPort = it[6] as String,
                )
            },
        )
    }
}

@Composable
fun rememberDeviceConnectionDraft(): DeviceConnectionDraft =
    rememberSaveable(saver = DeviceConnectionDraft.Saver) { DeviceConnectionDraft() }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceConnectionMethodSelector(
    selected: ConnectionMethod?,
    onSelect: (ConnectionMethod?) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val options = listOf(
            null to "局域网服务", ConnectionMethod.TCP to "TCP",
            ConnectionMethod.WIRELESS_CODE to "配对码", ConnectionMethod.WIRELESS_QR to "二维码",
        )
        options.forEach { (method, label) ->
            FilterChip(
                selected = selected == method,
                onClick = { if (method != selected) onSelect(method) },
                modifier = Modifier.heightIn(min = 48.dp),
                label = { Text(label, style = MaterialTheme.typography.bodyMedium) },
            )
        }
    }
}

@Composable
private fun ManualConnectionSection(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Panel {
        TextButton(
            { onExpandedChange(!expanded) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("connection-expand"),
        ) {
            Text(if (expanded) "连接目标设备 · 收起" else "连接目标设备 · 展开", style = MaterialTheme.typography.titleMedium)
        }
        if (expanded) content()
    }
}

@Composable
fun NearbyDeviceScanHeader(
    scanning: Boolean,
    status: String,
    refresh: () -> Unit,
) {
    val rotation = if (scanning) {
        val transition = rememberInfiniteTransition(label = "device-scan")
        val angle by transition.animateFloat(
            0f, 360f, infiniteRepeatable(tween(RemoteDimensions.DeviceScanRotationMillis, easing = LinearEasing)),
            label = "refresh-rotation",
        )
        angle
    } else 0f
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(ManagementIcons.Device, null, Modifier.size(RemoteDimensions.DeviceIcon), tint = RemoteColors.Secondary)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            SectionTitle("附近与已保存设备")
            Text(status, style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
        }
        IconButton(
            refresh, enabled = !scanning,
            modifier = Modifier.size(48.dp).testTag("refresh-adb-devices").semantics {
                stateDescription = status
            },
        ) {
            Icon(ManagementIcons.Refresh, "重新扫描设备",
                Modifier.size(RemoteDimensions.DeviceIcon).rotate(rotation).testTag("adb-scan-icon"))
        }
    }
}

@Composable
fun DeviceReachabilityLabel(online: Boolean, scanning: Boolean, modifier: Modifier = Modifier) {
    Text(
        if (online) "在线" else if (scanning) "正在检测" else "未检测到在线",
        modifier = modifier,
        style = MaterialTheme.typography.bodySmall,
        color = if (online) RemoteColors.Action else RemoteColors.Secondary,
    )
}

@Composable
fun DeviceConnectingIndicator(modifier: Modifier = Modifier) {
    CircularProgressIndicator(
        modifier.size(RemoteDimensions.DeviceConnectingIndicator),
        color = RemoteColors.Action,
        strokeWidth = RemoteDimensions.DeviceConnectingStroke,
    )
}

@Composable
fun NearbyDevicesSection(
    devices: List<DeviceListEntry>,
    scanning: Boolean,
    status: String,
    refresh: () -> Unit,
    discoveryError: String? = null,
    scanDetails: String? = null,
    row: @Composable (DeviceListEntry) -> Unit,
) {
    Panel(Modifier.testTag("device-discovery-header")) {
        NearbyDeviceScanHeader(scanning, status, refresh)
        scanDetails?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary,
                modifier = Modifier.testTag("device-scan-details"))
        }
        Text(
            "自动查找同网段 ADB 与遥控服务，点击设备后连接。",
            style = MaterialTheme.typography.bodyMedium,
            color = RemoteColors.Secondary,
        )
        discoveryError?.let { Text(it, color = RemoteColors.Warning) }
    }
    Surface(
        color = RemoteColors.Surface,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.testTag("unified-device-list"),
    ) {
        Column {
            if (devices.isEmpty()) Text(
                if (scanning) "正在寻找设备…" else "暂未找到设备，可重新扫描或手动添加。",
                modifier = Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = RemoteColors.Secondary,
            )
            devices.forEachIndexed { index, entry ->
                key(entry.key) {
                    if (index > 0) HorizontalDivider(color = RemoteColors.Divider, thickness = 0.5.dp)
                    row(entry)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceListRow(
    entry: DeviceListEntry,
    connected: Boolean,
    connecting: Boolean,
    scanning: Boolean,
    managementEnabled: Boolean,
    onConnect: () -> Unit,
    onRename: (String, String) -> Unit,
    onForget: (String) -> Unit,
    connectEnabled: Boolean = true,
    onWirelessPairing: (() -> Unit)? = null,
) {
    var showManagement by remember { mutableStateOf(false) }
    val online = connected || entry.service != null || entry.adbDevice != null
    val connectLabel = when {
        entry.service != null || entry.history.isNotEmpty() -> "连接"
        entry.adbDevice?.wireless == true -> "无线配对"
        entry.adbDevice != null -> "连接并部署"
        else -> "连接"
    }
    val addressTag = entry.host.ifBlank { entry.key }
    Column(Modifier.fillMaxWidth().testTag("device-row-$addressTag")) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(ManagementIcons.Device, null, Modifier.size(RemoteDimensions.DeviceIcon), tint = if (connected) RemoteColors.Action else RemoteColors.Secondary)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(entry.name, style = MaterialTheme.typography.bodyLarge)
                Text(entry.host, style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (entry.history.isNotEmpty()) DeviceSource(ManagementIcons.Clock, "已保存")
                    entry.service?.let { service ->
                        DeviceSource(ManagementIcons.Service, "局域网服务 · ${service.port}")
                    }
                    val visiblePort = entry.service?.port ?: entry.history.firstOrNull()?.runtimePort
                    if (entry.service == null) visiblePort?.let { port ->
                        DeviceSource(ManagementIcons.Service, "已保存服务 · $port")
                    }
                    entry.connectingPort?.takeIf { connecting && !connected && it != visiblePort }?.let { port ->
                        DeviceSource(ManagementIcons.Service, "连接目标 · $port")
                    }
                    entry.adbDevice?.takeUnless { it.wireless }?.let { adb ->
                        DeviceSource(ManagementIcons.Adb, "ADB · ${adb.port}")
                    }
                    entry.wirelessEndpoint?.let { adb ->
                        DeviceSource(ManagementIcons.Adb, "无线调试 · ${adb.port}")
                    }
                }
                DeviceReachabilityLabel(online, scanning, Modifier.testTag("device-online-$addressTag"))
                if (connected) Text("当前连接", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Action)
            }
            TextButton(onClick = onConnect, enabled = connectEnabled && !connected && !connecting, modifier = Modifier.heightIn(min = 48.dp)) {
                if (connecting && !connected) {
                    DeviceConnectingIndicator(Modifier.testTag("device-connecting-$addressTag"))
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (connected) "已连接" else if (connecting) "连接中" else connectLabel)
            }
            if (entry.history.isNotEmpty()) IconButton({ showManagement = !showManagement }, Modifier.size(48.dp)) {
                Icon(ManagementIcons.More, "管理 ${entry.name}")
            }
        }
        if (onWirelessPairing != null && entry.hasUnpairedWirelessEndpoint && connectLabel != "无线配对") TextButton(
            onWirelessPairing, enabled = connectEnabled && !connecting,
            modifier = Modifier.align(Alignment.End).padding(end = 16.dp).heightIn(min = 48.dp),
        ) { Text("无线配对") }
        if (showManagement) Column(Modifier.padding(horizontal = 16.dp)) {
            entry.history.forEach { device ->
                Row(Modifier.fillMaxWidth().padding(bottom = 12.dp).height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DeviceNameEditor(device.id, device.visibleName, managementEnabled, Modifier.weight(1f).fillMaxHeight()) { onRename(device.id, it) }
                    OutlinedButton({ onForget(device.id) }, enabled = managementEnabled,
                        modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.small, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) { Text("从已保存记录移除") }
                }
            }
        }
    }
}

@Composable
private fun DeviceSource(icon: ImageVector, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(icon, null, Modifier.size(RemoteDimensions.DeviceSourceIcon), tint = RemoteColors.Secondary)
        Text(label, style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
    }
}

@Composable
fun ManualDeviceConnectionForm(
    draft: DeviceConnectionDraft,
    pairingCodeState: MutableState<String>,
    enabled: Boolean,
    revealRequest: Int = 0,
    onLan: (String, Int) -> Unit,
    onTcp: (String, Int, Int) -> Unit,
    onPair: (WirelessPairingInput, Int) -> Unit,
    onQr: (Int) -> Unit,
    onCheckAdb: (String, Int) -> Unit,
    inProgress: Boolean = false,
    hostAllowed: (String) -> Boolean = ::isDeviceIpv4OrHostname,
) {
    val method = draft.method.value
    val host = draft.host.value
    val address = host.trim()
    val validHost = hostAllowed(address)
    val portState = if (method == ConnectionMethod.TCP) draft.adbPort else draft.pairingPort
    val adbPort = portState.value
    val runtimePort = draft.runtimePort.value
    val wirelessPort = draft.wirelessPort.value
    val pairingCode = pairingCodeState.value
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun finishInput() {
        focus.clearFocus()
        keyboard?.hide()
    }
    val connectionFields = remember { BringIntoViewRequester() }
    LaunchedEffect(revealRequest) {
        if (revealRequest > 0) connectionFields.bringIntoView()
    }
    ManualConnectionSection(draft.expanded.value, { draft.expanded.value = it }) {
        DeviceConnectionMethodSelector(method) {
            draft.method.value = it
            pairingCodeState.value = ""
        }
        if (method == null) {
            LanConnectionForm(host, { draft.host.value = it }, runtimePort, { draft.runtimePort.value = it },
                blocked = !enabled, hostAllowed = hostAllowed, connect = onLan)
            if (inProgress) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("device-connection-progress"))
            return@ManualConnectionSection
        }
        val portModifier = Modifier.bringIntoViewRequester(connectionFields)
        if (method != ConnectionMethod.WIRELESS_QR) DeviceHostField(host, enabled, invalid = address.isNotEmpty() && !validHost) { draft.host.value = it }
        when (method) {
            ConnectionMethod.TCP -> DevicePortField(adbPort, { portState.value = it }, "ADB 端口", portModifier, enabled)
            ConnectionMethod.WIRELESS_CODE -> WirelessPairingFields(
                adbPort, { portState.value = it }, pairingCode, { pairingCodeState.value = it },
                wirelessPort, { draft.wirelessPort.value = it }, portModifier, enabled,
            )
            ConnectionMethod.WIRELESS_QR -> Unit
        }
        RuntimePortField(runtimePort, enabled) { draft.runtimePort.value = it }
        val debugPort = connectionPortNumber(adbPort)
        if (method == ConnectionMethod.TCP) {
            TextButton(
                onClick = {
                    val number = debugPort ?: return@TextButton
                    finishInput()
                    onCheckAdb(address, number)
                },
                enabled = enabled && validHost && debugPort != null,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("检查 ADB") }
        }
        if (inProgress) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("device-connection-progress"))
        val servicePort = connectionPortNumber(runtimePort)
        val pairing = wirelessPairingInput(host, adbPort, pairingCode, wirelessPort)
        val valid = when (method) {
            ConnectionMethod.TCP -> validHost && debugPort != null
            ConnectionMethod.WIRELESS_CODE -> validHost && pairing != null
            ConnectionMethod.WIRELESS_QR -> true
        }
        Button(
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            enabled = enabled && servicePort != null && valid,
            onClick = {
                val targetPort = servicePort ?: return@Button
                finishInput()
                when (method) {
                    ConnectionMethod.TCP -> debugPort?.let { onTcp(address, it, targetPort) }
                    ConnectionMethod.WIRELESS_CODE -> pairing?.let {
                        onPair(it, targetPort)
                        pairingCodeState.value = ""
                    }
                    ConnectionMethod.WIRELESS_QR -> onQr(targetPort)
                }
            },
        ) {
            Text(if (method == ConnectionMethod.WIRELESS_QR) "显示配对二维码" else "连接并部署")
        }
    }
}

@Composable
fun DeviceHostField(host: String, enabled: Boolean = true, invalid: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        host, onChange, enabled = enabled, isError = invalid,
        supportingText = if (invalid) ({ Text("请输入有效的 IP 地址或主机名") }) else null, label = { Text("目标设备 IP / 主机名") },
        modifier = Modifier.fillMaxWidth().testTag("runtime-host"), singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
    )
}

@Composable
fun RuntimePortField(port: String, enabled: Boolean = true, onChange: (String) -> Unit) =
    DevicePortField(port, onChange, "遥控服务端口", Modifier.testTag("runtime-port"), enabled, ImeAction.Done)

@Composable
fun DevicePortField(
    port: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    imeAction: ImeAction = ImeAction.Next,
    validationMessage: String? = null,
) {
    val error = validationMessage ?: "请输入 1–65535 范围内的端口"
        .takeIf { port.isNotBlank() && connectionPortNumber(port) == null }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        port, onChange, enabled = enabled, label = { Text(label) },
        modifier = modifier.fillMaxWidth(), singleLine = true,
        isError = error != null,
        supportingText = if (error != null) ({ Text(error) }) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = imeAction),
        keyboardActions = KeyboardActions(onDone = {
            focus.clearFocus()
            keyboard?.hide()
        }),
    )
}

@Composable
fun WirelessPairingCodeField(code: String, onChange: (String) -> Unit, enabled: Boolean = true) {
    OutlinedTextField(
        code, { value -> onChange(value.filter { it in '0'..'9' }.take(6)) },
        modifier = Modifier.fillMaxWidth(), enabled = enabled,
        label = { Text("六位配对码") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Next),
        visualTransformation = PasswordVisualTransformation(),
    )
}

fun connectionPortNumber(input: String): Int? = input.trim().toIntOrNull()?.takeIf { it in 1..65535 }

class WirelessPairingInput(val host: String, val pairingPort: Int, val code: String, val connectionPort: Int?)

fun wirelessPairingInput(host: String, pairingPort: String, code: String, connectionPort: String): WirelessPairingInput? {
    val address = host.trim().takeIf(String::isNotEmpty) ?: return null
    val pair = connectionPortNumber(pairingPort) ?: return null
    if (code.length != 6 || code.any { it !in '0'..'9' }) return null
    val connection = if (connectionPort.isBlank()) null else connectionPortNumber(connectionPort) ?: return null
    if (connection == pair) return null
    return WirelessPairingInput(address, pair, code, connection)
}

@Composable
fun WirelessPairingFields(
    pairingPort: String, onPairingPortChange: (String) -> Unit,
    code: String, onCodeChange: (String) -> Unit,
    connectionPort: String, onConnectionPortChange: (String) -> Unit,
    pairingPortModifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val matchingPorts = connectionPortNumber(connectionPort)?.let { it == connectionPortNumber(pairingPort) } == true
    DevicePortField(pairingPort, onPairingPortChange, "目标设备配对端口", pairingPortModifier, enabled)
    WirelessPairingCodeField(code, onCodeChange, enabled)
    DevicePortField(
        connectionPort, onConnectionPortChange, "连接端口（可选）",
        enabled = enabled, imeAction = ImeAction.Done,
        validationMessage = "连接端口必须与配对端口不同".takeIf { matchingPorts },
    )
    Text(
        "留空自动发现；无法发现时，填写无线调试首页的连接端口，与配对端口不同。",
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
fun LanConnectionPanel(
    host: String,
    onHostChange: (String) -> Unit,
    port: String,
    onPortChange: (String) -> Unit,
    connected: Boolean,
    blocked: Boolean,
    connect: (String, Int) -> Unit,
    disconnect: () -> Unit,
    cancel: (() -> Unit)? = null,
) = Panel {
    LanConnectionForm(host, onHostChange, port, onPortChange, blocked, connect = connect)
    OutlinedButton(
        cancel ?: disconnect, enabled = cancel != null || (connected && !blocked),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small,
    ) { Text(if (cancel != null) "取消连接" else "断开连接") }
}

@Composable
fun LanConnectionForm(
    host: String,
    onHostChange: (String) -> Unit,
    port: String,
    onPortChange: (String) -> Unit,
    blocked: Boolean,
    hostAllowed: (String) -> Boolean = String::isNotBlank,
    connect: (String, Int) -> Unit,
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val address = host.trim()
    val validHost = hostAllowed(address)
    val number = connectionPortNumber(port)
    SectionTitle("局域网服务", "已有服务可直接连接。")
    DeviceHostField(host, enabled = !blocked, invalid = address.isNotEmpty() && !validHost, onChange = onHostChange)
    RuntimePortField(port, enabled = !blocked, onChange = onPortChange)
    ActionButton("连接服务", !blocked && validHost && number != null) {
        number?.let {
            focus.clearFocus()
            keyboard?.hide()
            connect(address, it)
        }
    }
}
