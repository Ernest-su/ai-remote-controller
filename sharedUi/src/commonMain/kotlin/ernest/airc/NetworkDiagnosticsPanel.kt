package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

@Composable
fun DeviceDiagnosticsPanel(
    state: DiagnosticState,
    manualHost: String,
    manualPort: String,
    currentHost: String?,
    currentPort: Int?,
    enabled: Boolean,
    onRun: (String, Int) -> Unit,
    onCancel: () -> Unit,
    savedDevice: RememberedDevice? = null,
    hostAllowed: (String) -> Boolean = ::isDeviceIpv4OrHostname,
) {
    val enteredHost = manualHost.trim()
    val liveEndpoint = !currentHost.isNullOrBlank() && (currentPort ?: 0) in 1..65535
    val host = enteredHost.ifBlank { (if (liveEndpoint) currentHost else savedDevice?.host).orEmpty() }
    val port = when {
        enteredHost.isNotEmpty() -> connectionPortNumber(manualPort)
        liveEndpoint -> currentPort
        else -> savedDevice?.runtimePort
    }
    val valid = hostAllowed(host) && port != null && port in 1..65535
    NetworkDiagnosticsPanel(state, enabled && valid, {
        port?.let { onRun(host, it) }
    }, onCancel, target = if (valid) "$host:$port" else "")
}

@Composable
fun NetworkDiagnosticsPanel(state: DiagnosticState, enabled: Boolean, onRun: () -> Unit, onCancel: () -> Unit, target: String = "") = Panel {
    SectionTitle("网络诊断", "分阶段检查目标服务地址。可手动填写其他地址。")
    if (target.isNotBlank()) Text(target, color = RemoteColors.Secondary)
    ActionButton(if (state.running) "正在诊断…" else "诊断服务连接", enabled && !state.running, onRun)
    if (state.running) { LinearProgressIndicator(Modifier.fillMaxWidth()); TextButton(onCancel) { Text("取消诊断") } }
    state.target?.takeIf { it != target }?.let {
        val label = if (state.running) "正在检查" else "上次诊断目标"
        Text("$label · $it", color = RemoteColors.Secondary)
    }
    state.stages.forEach { stage ->
        val status = when (stage.outcome) { DiagnosticOutcome.PASSED -> "通过"; DiagnosticOutcome.FAILED -> "失败"; DiagnosticOutcome.SKIPPED -> "未检查" }
        Text("${stage.name} · $status${stage.elapsedMs?.let { " · ${it}ms" }.orEmpty()}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("diagnostic-${stage.name}"))
        Text(stage.detail, color = RemoteColors.Secondary)
    }
}
