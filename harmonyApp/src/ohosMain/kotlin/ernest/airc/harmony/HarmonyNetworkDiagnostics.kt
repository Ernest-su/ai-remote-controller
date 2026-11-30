package ernest.airc.harmony

import ernest.airc.DiagnosticOutcome
import ernest.airc.DiagnosticStage
import ernest.airc.DiagnosticState
import ernest.airc.diagnosticAdvertisement
import ernest.airc.isDeviceIpv4OrHostname
import ernest.airc.PROTOCOL_VERSION
import ernest.airc.RuntimeStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlin.time.TimeSource

internal object HarmonyNetworkDiagnostics {
    private val mutable = MutableStateFlow(DiagnosticState())
    val state = mutable.asStateFlow()
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var discoveryJob: Job? = null
    private var activeId: String? = null
    private var mark = TimeSource.Monotonic.markNow()
    private var host = ""
    private var port = 0
    private var deviceId: String? = null
    private val resolvedAddresses = MutableStateFlow(emptySet<String>())

    fun run(host: String, port: Int) {
        if (activeId != null || port !in 1..65535 || !isDeviceIpv4OrHostname(host)) return
        this.host = host
        this.port = port
        deviceId = null
        resolvedAddresses.value = emptySet()
        mark = TimeSource.Monotonic.markNow()
        val id = HarmonyTransport.nextId()
        activeId = id
        mutable.value = DiagnosticState(
            running = true,
            target = "$host:$port",
            stages = listOf(DiagnosticStage("ADB", DiagnosticOutcome.SKIPPED, null, "未保留已授权的 ADB 会话。可在设备页单独检查 ADB。")),
        )
        if (!dispatch(id, "device-diagnostic-start", "$host:$port")) {
            receive(id, "device-diagnostic-error", "无法启动诊断连接")
        }
    }

    fun receive(id: String, kind: String, payload: String) {
        if (activeId != id) return
        if (kind == "device-diagnostic-addresses") {
            resolvedAddresses.value = runCatching { json.decodeFromString<Set<String>>(payload) }.getOrDefault(emptySet())
            return
        }
        if (discoveryJob != null) return
        when (kind) {
            "device-diagnostic-http" -> {
                val status = runCatching { json.decodeFromString<RuntimeStatus>(payload) }.getOrNull()
                if (status == null || status.protocol != PROTOCOL_VERSION || status.deviceId.isBlank()) {
                    receive(id, "device-diagnostic-error", "服务状态无效或协议不匹配")
                    return
                }
                deviceId = status.deviceId
                append("runtime HTTP", DiagnosticOutcome.PASSED, "协议 ${status.protocol}，服务 ${status.version}")
                mark = TimeSource.Monotonic.markNow()
            }
            "device-diagnostic-connected" -> {
                append("WebSocket", DiagnosticOutcome.PASSED, "握手通过")
                finish(id)
            }
            "device-diagnostic-error" -> {
                append(if (deviceId != null) "WebSocket" else "runtime HTTP", DiagnosticOutcome.FAILED, payload.take(160))
                if (deviceId == null) append("WebSocket", DiagnosticOutcome.SKIPPED, "先核对服务地址、端口和协议。", timed = false)
                finish(id)
            }
        }
    }

    fun cancel() {
        val id = activeId ?: return
        activeId = null
        discoveryJob?.cancel()
        discoveryJob = null
        mutable.value = mutable.value.copy(running = false, stages = mutable.value.stages +
            DiagnosticStage("诊断", DiagnosticOutcome.SKIPPED, null, "诊断已取消。"))
        dispatch(id, "device-diagnostic-stop", "")
    }

    private fun finish(id: String) {
        mark = TimeSource.Monotonic.markNow()
        val targetHost = host
        val targetPort = port
        val expectedDeviceId = deviceId
        discoveryJob = scope.launch(start = CoroutineStart.LAZY) {
            val found = withTimeoutOrNull(5_000L) {
                combine(HarmonyDeviceDiscovery.state, resolvedAddresses) { discovery, addresses ->
                    val match = discovery.advertised.diagnosticAdvertisement(targetHost, targetPort, addresses, expectedDeviceId)
                    (match to discovery.error).takeIf { match != null || discovery.error != null }
                }.mapNotNull { it }.first()
            }
            if (activeId != id) return@launch
            val match = found?.first
            val (outcome, detail) = when {
                match != null -> DiagnosticOutcome.PASSED to "已观察到匹配公告：${match.name}"
                found?.second != null -> DiagnosticOutcome.FAILED to "发现服务读取失败，请检查局域网组播和系统权限。"
                else -> DiagnosticOutcome.SKIPPED to "未观察到匹配公告；检查同一局域网及组播设置，或使用手动连接。"
            }
            append("mDNS", outcome, detail)
            activeId = null
            discoveryJob = null
            mutable.value = mutable.value.copy(running = false)
        }
        discoveryJob?.start()
    }

    private fun append(name: String, outcome: DiagnosticOutcome, detail: String, timed: Boolean = true) {
        val elapsed = if (timed) mark.elapsedNow().inWholeMilliseconds else null
        mutable.value = mutable.value.copy(stages = mutable.value.stages + DiagnosticStage(name, outcome, elapsed, detail))
    }
}
