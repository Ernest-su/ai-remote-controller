package ernest.airc

import kotlinx.serialization.Serializable

@Serializable
data class DiscoveredService(val name: String, val host: String, val port: Int, val attributes: Map<String, String>)

private fun discoveryAddressKey(host: String) = host.trim().lowercase().removePrefix("[").removeSuffix("]")

fun List<DiscoveredService>.diagnosticAdvertisement(
    host: String, port: Int, resolvedAddresses: Set<String> = emptySet(), expectedDeviceId: String? = null,
): DiscoveredService? {
    fun key(value: String): String = value.trim().removeSuffix(".").removeSurrounding("[", "]").lowercase()
    val candidates = resolvedAddresses.mapTo(mutableSetOf(key(host)), ::key)
    return firstOrNull {
        it.port == port && key(it.host) in candidates &&
            (expectedDeviceId == null || it.attributes["id"] == expectedDeviceId)
    }
}

private val deviceHostLabel = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")

fun isDeviceIpv4OrHostname(address: String): Boolean {
    if (address.length > 254) return false
    val labels = address.removeSuffix(".").split('.')
    if (labels.any { !it.matches(deviceHostLabel) }) return false
    return labels.size != 4 || labels.any { label -> label.any { it !in '0'..'9' } } ||
        labels.all { it.toIntOrNull()?.let { value -> value in 0..255 } == true }
}

fun savedTcpAdbPorts(devices: List<RememberedDevice>): Map<String, List<Int>> =
    savedPortsByHost(devices) { device -> device.adbPort.takeIf { device.method == ConnectionMethod.TCP } }

fun savedRuntimePorts(devices: List<RememberedDevice>): Map<String, List<Int>> =
    savedPortsByHost(devices, RememberedDevice::runtimePort)

private fun savedPortsByHost(
    devices: List<RememberedDevice>,
    portOf: (RememberedDevice) -> Int?,
): Map<String, List<Int>> =
    devices.mapNotNull { device ->
        val host = device.host?.trim()?.takeIf(String::isNotEmpty)
        val port = portOf(device)?.takeIf { it in 1..65535 }
        if (host != null && port != null) host to port else null
    }.groupBy({ it.first }, { it.second }).mapValues { (_, ports) -> ports.distinct() }

fun tcpAdbRecoveryPorts(discoveredPort: Int?, savedPort: Int?): List<Int> =
    listOfNotNull(discoveredPort, savedPort, 5555).filter { it in 1..65535 }.distinct()

fun preferredDiscoveredService(
    candidates: List<DiscoveredService>,
    remembered: RememberedDevice?,
): DiscoveredService? {
    val savedAddress = remembered?.host?.let(::discoveryAddressKey)
    val atSavedAddress = candidates.filter { discoveryAddressKey(it.host) == savedAddress }
    return atSavedAddress.firstOrNull { it.port == remembered?.runtimePort }
        ?: atSavedAddress.firstOrNull()
        ?: candidates.firstOrNull()
}

@Serializable
data class DiscoveredAdbDevice(
    val host: String,
    val model: String? = null,
    val product: String? = null,
    val device: String? = null,
    val port: Int = 5555,
    val wireless: Boolean = false,
) {
    val name: String get() = model ?: product ?: device ?: "Android 设备 · $host"
}

data class DeviceListEntry(
    val key: String,
    val history: List<RememberedDevice>,
    val service: DiscoveredService?,
    val adbDevice: DiscoveredAdbDevice?,
    val connectingName: String? = null,
    val wirelessEndpoint: DiscoveredAdbDevice? = adbDevice?.takeIf { it.wireless },
    val connectingHost: String? = null,
    val connectingPort: Int? = null,
) {
    fun matchesDeviceId(deviceId: String?): Boolean = !deviceId.isNullOrBlank() &&
        (service?.attributes?.get("id") == deviceId || history.any { it.id == deviceId })

    val expectedRuntimeDeviceId: String?
        get() = service?.attributes?.get("id")?.takeIf(String::isNotBlank) ?: history.firstOrNull()?.id

    val adbHost get() = adbDevice?.host
    val adbPort get() = adbDevice?.port ?: history.firstOrNull { it.adbPort != null }?.adbPort
    val hasUnpairedWirelessEndpoint get() = wirelessEndpoint != null &&
        history.none { it.method != ConnectionMethod.TCP }
    val host get() = service?.host ?: adbHost ?: history.firstOrNull()?.host ?: connectingHost ?: key.takeUnless { it.startsWith("id:") }.orEmpty()
    val name get() = sequenceOf(history.firstOrNull()?.visibleName, connectingName, service?.attributes?.get("name"), service?.name,
        adbDevice?.name).firstOrNull { !it.isNullOrBlank() } ?: "Android 设备 · $host"
}

/** Match services to saved identities before grouping discoveries that only have an address. */
fun mergeDeviceList(
    saved: List<RememberedDevice>,
    discovered: List<DiscoveredService>,
    adbDevices: List<DiscoveredAdbDevice>,
    selected: String?,
    connecting: RememberedDevice? = null,
): List<DeviceListEntry> {
    fun addressKey(host: String) = discoveryAddressKey(host)
    fun identityKey(id: String) = "id:$id"
    fun serviceId(service: DiscoveredService) = service.attributes["id"]?.takeIf(String::isNotBlank)
    val servicesByAddress = discovered.groupBy { addressKey(it.host) }
    val savedByAddress = saved.filter { !it.host.isNullOrBlank() }.groupBy { addressKey(checkNotNull(it.host)) }
    val multiplePorts = (servicesByAddress.keys + savedByAddress.keys).filterTo(mutableSetOf()) { address ->
        (servicesByAddress[address].orEmpty().map { it.port } +
            savedByAddress[address].orEmpty().mapNotNull { it.runtimePort }).distinct().size > 1
    }
    fun endpointKey(address: String, port: Int?): String =
        if (address in multiplePorts && port != null) "endpoint:$address:$port" else address
    fun serviceKey(service: DiscoveredService): String =
        serviceId(service)?.let(::identityKey) ?: endpointKey(addressKey(service.host), service.port)
    val servicesWithIdentity = discovered.filter { serviceId(it) != null }
        .groupBy { addressKey(it.host) to it.port }
    val distinctDiscoveries = discovered.filter {
        serviceId(it) != null || (addressKey(it.host) to it.port) !in servicesWithIdentity
    }
    val savedById = saved.associateBy { it.id }
    val services = distinctDiscoveries.groupBy(::serviceKey).mapValues { (_, candidates) ->
        val remembered = serviceId(candidates.first())?.let(savedById::get)
        checkNotNull(preferredDiscoveredService(candidates, remembered))
    }
    fun savedKey(device: RememberedDevice): String {
        val identity = identityKey(device.id)
        val address = device.host?.takeIf(String::isNotBlank)?.let(::addressKey) ?: return identity
        val candidates = servicesByAddress[address].orEmpty()
        if (identity in services) return identity
        if (candidates.isEmpty()) return endpointKey(address, device.runtimePort)
        val matchingEndpoint = candidates.filter { device.runtimePort == it.port }
        if (matchingEndpoint.any { serviceId(it) != null }) return identity
        return matchingEndpoint.firstOrNull()?.let(::serviceKey)
            ?: if (device.runtimePort == null && address !in multiplePorts && candidates.none { serviceId(it) != null }) {
                address
            } else identity
    }
    val history = saved.groupBy(::savedKey)
    val liveKeysByAddress = services.entries.groupBy { addressKey(it.value.host) }
    val addressesWithMultipleTcpPorts = adbDevices.filterNot { it.wireless }.groupBy { addressKey(it.host) }
        .filterValues { endpoints -> endpoints.map { it.port }.distinct().size > 1 }.keys
    fun tcpKey(address: String, port: Int) = "adb:$address:$port"
    val adb = adbDevices.groupBy { device ->
        val address = addressKey(device.host)
        val live = liveKeysByAddress[address].orEmpty()
        if (device.wireless) return@groupBy live.singleOrNull()?.key ?: address
        val matchingSavedKeys = savedByAddress[address].orEmpty()
            .filter { it.method == ConnectionMethod.TCP && it.adbPort == device.port }
            .filterNot { remembered ->
                val currentService = services[identityKey(remembered.id)]
                val candidates = servicesByAddress[address].orEmpty()
                val advertisedId = if (remembered.runtimePort == null) {
                    candidates.singleOrNull()?.let(::serviceId)
                } else {
                    candidates.filter { it.port == remembered.runtimePort }
                        .mapNotNull(::serviceId).distinct().singleOrNull()
                }
                (currentService != null && addressKey(currentService.host) != address) ||
                    (advertisedId != null && advertisedId != remembered.id)
            }
            .map(::savedKey).distinct()
        val savedMatch = matchingSavedKeys.singleOrNull()
        when {
            savedMatch != null -> savedMatch
            address in addressesWithMultipleTcpPorts -> tcpKey(address, device.port)
            matchingSavedKeys.isEmpty() -> live.singleOrNull()?.key ?: address
            else -> address
        }
    }
    val connectingKey = connecting?.let { device ->
        if (device.id in savedById || identityKey(device.id) in services) savedKey(device)
        else device.host?.takeIf(String::isNotBlank)?.let(::addressKey)?.let { address ->
            val port = device.runtimePort
            val standaloneTcp = device.adbPort?.takeIf { device.method == ConnectionMethod.TCP }
                ?.let { tcpKey(address, it) }?.takeIf(adb::containsKey)
            if (standaloneTcp != null) standaloneTcp
            else if (port == null) liveKeysByAddress[address]?.singleOrNull()?.key ?: address
            else {
                val discoveredAtAddress = distinctDiscoveries.filter { addressKey(it.host) == address }
                val savedAtAddress = savedByAddress[address].orEmpty()
                val endpointKeys = (discoveredAtAddress.filter { it.port == port }.map(::serviceKey) +
                    savedAtAddress.filter { it.runtimePort == port }.map(::savedKey)).distinct()
                endpointKeys.singleOrNull() ?: if (discoveredAtAddress.isEmpty() && savedAtAddress.isEmpty()) address
                else "pending:$address:$port"
            }
        }
    }
    return (history.keys + services.keys + adb.keys + listOfNotNull(connectingKey)).distinct().map { key ->
        val endpoints = adb[key].orEmpty()
        val tcp = endpoints.firstOrNull { !it.wireless }
        val wireless = endpoints.firstOrNull { it.wireless }
        val attempt = connecting?.takeIf { key == connectingKey }
        DeviceListEntry(
            key, history[key].orEmpty().sortedByDescending { it.lastConnectedAt }, services[key], tcp ?: wireless,
            connectingName = attempt?.visibleName, wirelessEndpoint = wireless,
            connectingHost = attempt?.host, connectingPort = attempt?.runtimePort,
        )
    }.sortedWith(compareByDescending<DeviceListEntry> { entry -> entry.matchesDeviceId(selected) }
        .thenByDescending { it.service != null || it.adbHost != null }.thenBy { it.host })
}
