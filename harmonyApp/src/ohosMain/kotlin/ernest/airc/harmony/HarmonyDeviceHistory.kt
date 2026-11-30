package ernest.airc.harmony

import ernest.airc.ConnectionMethod
import ernest.airc.RememberedDevice
import ernest.airc.RuntimeStatus
import ernest.airc.rememberDevice
import ernest.airc.renameDevice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

internal object HarmonyDeviceHistory {
    private val entries = MutableStateFlow<List<RememberedDevice>>(emptyList())
    val state = entries.asStateFlow()
    private val loaded = MutableStateFlow(false)
    val isLoaded = loaded.asStateFlow()

    fun load(payload: String) {
        runCatching { Json.decodeFromString<List<RememberedDevice>>(payload) }.getOrNull()?.let {
            entries.value = it.filter { device ->
                !device.host.isNullOrBlank() && device.runtimePort?.let { it in 1..65535 } == true
            }.distinctBy(RememberedDevice::id)
        }
        loaded.value = true
    }

    @OptIn(ExperimentalTime::class)
    fun remember(
        status: RuntimeStatus, host: String, port: Int, method: ConnectionMethod, adbPort: Int?, wirelessGuid: String? = null,
    ) {
        val device = RememberedDevice(status.deviceId, status.name ?: host, method, host, adbPort,
            wirelessGuid = wirelessGuid, runtimePort = port, lastConnectedAt = Clock.System.now().toEpochMilliseconds())
        save(rememberDevice(entries.value, device))
    }

    fun rename(id: String, name: String) = save(renameDevice(entries.value, id, name))
    fun forget(id: String) {
        save(entries.value.filterNot { it.id == id })
        HarmonyTransport.cancelReconnectFor(id)
        HarmonyTransport.forgetOnlineRelease(id)
    }

    fun updateWirelessPort(id: String, host: String, port: Int) {
        val saved = entries.value.firstOrNull { it.id == id && it.host == host && it.method != ConnectionMethod.TCP } ?: return
        if (saved.adbPort != port) save(entries.value.map { if (it.id == id) saved.copy(adbPort = port) else it })
    }

    fun updateAddress(id: String, host: String, port: Int, discoveredAdbPort: Int?) {
        val saved = entries.value.firstOrNull { it.id == id } ?: return
        val adbPort = discoveredAdbPort ?: saved.adbPort?.takeIf { saved.host == host }
        val updated = saved.copy(host = host, runtimePort = port, adbPort = adbPort)
        if (updated != saved) save(entries.value.map { if (it.id == id) updated else it })
    }

    private fun save(devices: List<RememberedDevice>) {
        entries.value = devices
        dispatch("", "device-history-save", Json.encodeToString(devices))
    }
}
