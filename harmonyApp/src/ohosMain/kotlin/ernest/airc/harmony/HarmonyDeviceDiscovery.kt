package ernest.airc.harmony

import ernest.airc.DiscoveredService
import ernest.airc.DiscoveredAdbDevice
import ernest.airc.RememberedDevice
import ernest.airc.PROTOCOL_VERSION
import ernest.airc.RUNTIME_SERVICE_TYPE
import ernest.airc.savedTcpAdbPorts
import ernest.airc.savedRuntimePorts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class HarmonyDiscoveryState(
    val advertised: List<DiscoveredService> = emptyList(),
    val probed: List<DiscoveredService> = emptyList(),
    val advertisedAdb: List<DiscoveredAdbDevice> = emptyList(),
    val tcpAdb: List<DiscoveredAdbDevice> = emptyList(),
    val wirelessAdb: List<DiscoveredService> = emptyList(),
    val error: String? = null,
    val scanResult: String? = null,
    val scanDetails: String? = null,
    val scanning: Boolean = false,
    val tcpAdbError: String? = null,
    val wirelessError: String? = null,
) {
    val scanStatus get() = when {
        scanning -> "正在扫描设备…"
        else -> scanResult ?: "等待扫描"
    }
    val services get() = (advertised + probed)
        .distinctBy { Triple(it.host, it.port, it.attributes["id"]?.takeIf(String::isNotBlank)) }
    val adb get() = (advertisedAdb + tcpAdb + wirelessAdb.map {
        DiscoveredAdbDevice(it.host, port = it.port, wireless = true)
    }).distinctBy { Triple(it.host, it.port.takeUnless { _ -> it.wireless }, it.wireless) }

    fun wirelessPort(host: String, guid: String): Int? = wirelessAdb.firstOrNull {
        it.host == host && it.name.contains(guid, ignoreCase = true)
    }?.port
}

internal object HarmonyDeviceDiscovery {
    private val mutable = MutableStateFlow(HarmonyDiscoveryState())
    val state = mutable.asStateFlow()
    private var activeId: String? = null
    private var scanOptions: String? = null
    private var scanPorts: String? = null

    fun start(port: Int, adbPort: Int, saved: List<RememberedDevice>) {
        val savedPorts = buildJsonObject {
            savedTcpAdbPorts(saved).forEach { (host, ports) ->
                put(host, buildJsonArray { ports.forEach { add(JsonPrimitive(it)) } })
            }
        }
        val runtimePorts = buildJsonObject {
            savedRuntimePorts(saved).forEach { (host, ports) ->
                put(host, buildJsonArray { ports.forEach { add(JsonPrimitive(it)) } })
            }
        }
        val adbPorts = listOf(adbPort, 5555).distinct().joinToString(" / ")
        scanPorts = "ADB $adbPorts · 遥控服务 $port"
        scanOptions = buildJsonObject {
            put("port", port)
            put("protocol", PROTOCOL_VERSION)
            put("adbPort", adbPort)
            put("savedAdbPorts", savedPorts)
            put("savedRuntimePorts", runtimePorts)
        }.toString()
        restart()
    }

    fun startRecovery() {
        scanOptions = null
        restart()
    }

    private fun restart() {
        val options = scanOptions
        val id = HarmonyTransport.nextId()
        activeId = id
        mutable.value = HarmonyDiscoveryState(scanning = options != null, scanDetails = scanPorts.takeIf { options != null })
        val action = if (options != null) "device-discovery-start" else "device-discovery-recovery-start"
        if (!dispatch(id, action, RUNTIME_SERVICE_TYPE.trimEnd('.'))) {
            receive(id, "device-discovery-error", "无法打开局域网发现")
        }
        if (options != null && !dispatch(id, "device-subnet-scan", options)) {
            receive(id, "device-discovery-scan-ended", "无法扫描当前局域网")
        }
    }

    fun stop() {
        val id = activeId ?: return
        activeId = null
        scanOptions = null
        mutable.value = HarmonyDiscoveryState()
        dispatch(id, "device-discovery-stop", "")
    }

    fun receive(id: String, kind: String, payload: String) {
        if (id != activeId) return
        when (kind) {
            "device-discovery-network-changed" -> restart()
            "device-discovery-results" -> runCatching { Json.decodeFromString<List<DiscoveredService>>(payload) }
                .getOrNull()?.let { results ->
                    mutable.value = mutable.value.copy(advertised = results.filter {
                        it.attributes["protocol"] == PROTOCOL_VERSION.toString()
                    })
                }
            "device-discovery-probe" -> runCatching { Json.decodeFromString<DiscoveredService>(payload) }
                .getOrNull()?.let { result -> mutable.value = mutable.value.copy(probed = mutable.value.probed + result) }
            "device-discovery-adb" -> runCatching { Json.decodeFromString<DiscoveredAdbDevice>(payload) }
                .getOrNull()?.let { result -> mutable.value = mutable.value.copy(tcpAdb = mutable.value.tcpAdb + result) }
            "device-discovery-tcp-adb" -> runCatching { Json.decodeFromString<List<DiscoveredService>>(payload) }
                .getOrNull()?.let { results ->
                    val devices = results.map { service ->
                        DiscoveredAdbDevice(
                            host = service.host,
                            port = service.port,
                            model = service.attributes["model"]?.takeIf(String::isNotBlank),
                            product = service.attributes["product"]?.takeIf(String::isNotBlank),
                            device = service.attributes["device"]?.takeIf(String::isNotBlank),
                        )
                    }
                    mutable.value = mutable.value.copy(advertisedAdb = devices, tcpAdbError = null)
                }
            "device-discovery-tcp-adb-error" -> mutable.value = mutable.value.copy(tcpAdbError = payload)
            "device-discovery-wireless-adb" -> runCatching { Json.decodeFromString<List<DiscoveredService>>(payload) }
                .getOrNull()?.let { results -> mutable.value = mutable.value.copy(wirelessAdb = results, wirelessError = null) }
            "device-discovery-wireless-adb-error" -> mutable.value = mutable.value.copy(wirelessError = payload)
            "device-discovery-error" -> mutable.value = mutable.value.copy(error = payload)
            "device-discovery-scan-scope" -> payload.toIntOrNull()?.takeIf { it > 0 }?.let { count ->
                if (mutable.value.scanning) scanPorts?.let { ports ->
                    mutable.value = mutable.value.copy(scanDetails = "IPv4 网段 · $count 个地址 · $ports")
                }
            }
            "device-discovery-scan-ended" -> mutable.value = mutable.value.copy(
                scanning = false, scanResult = payload.ifBlank { "网段扫描已结束" },
            )
        }
    }
}
