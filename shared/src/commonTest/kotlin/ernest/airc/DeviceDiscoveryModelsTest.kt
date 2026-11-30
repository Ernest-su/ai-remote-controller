package ernest.airc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeviceDiscoveryModelsTest {
    private val saved = RememberedDevice("tv", "TV", ConnectionMethod.TCP,
        host = "tv.local", runtimePort = 19876, lastConnectedAt = 1)

    @Test
    fun matchesDiagnosticAdvertisementsByEquivalentAddressAndExactPort() {
        val dns = service("TV.local.", 19876)
        val ipv6 = service("2001:db8::42", 19876)
        val advertisements = listOf(dns, ipv6)
        assertEquals(dns, advertisements.diagnosticAdvertisement("tv.LOCAL", 19876))
        assertEquals(ipv6, advertisements.diagnosticAdvertisement("[2001:DB8::42]", 19876))
        assertEquals(null, advertisements.diagnosticAdvertisement("tv.local", 9876))
        val numeric = service("192.0.2.15", 19876)
        assertEquals(numeric, listOf(numeric).diagnosticAdvertisement("tv.local", 19876, setOf("192.0.2.15")))
        assertEquals(null, listOf(numeric).diagnosticAdvertisement("tv.local", 9876, setOf("192.0.2.15")))
        val old = numeric.copy(attributes = mapOf("id" to "old"))
        val current = numeric.copy(attributes = mapOf("id" to "new"))
        assertEquals(current, listOf(old, current).diagnosticAdvertisement("192.0.2.15", 19876, expectedDeviceId = "new"))
        assertEquals(null, listOf(old).diagnosticAdvertisement("192.0.2.15", 19876, expectedDeviceId = "new"))
    }

    @Test
    fun validatesIpv4AndDnsLabelsWithoutResolvingThem() {
        listOf("localhost", "TV-lab.local.", "192.0.2.7", "255.255.255.255").forEach {
            assertTrue(isDeviceIpv4OrHostname(it), it)
        }
        listOf("", "https://tv.local", "tv..local", "-tv", "tv-", "tv.local:5555",
            "192.0.2.256", "9999999999.0.0.0", "a".repeat(64)).forEach {
            assertFalse(isDeviceIpv4OrHostname(it), it)
        }
    }

    @Test
    fun diagnosticFallbackPrefersTheTargetAndSkipsInvalidSavedEndpoints() {
        val recent = saved.copy(id = "recent", runtimePort = 19912, lastConnectedAt = 2)
        val invalid = recent.copy(id = "invalid", runtimePort = 0, lastConnectedAt = 3)
        val missingHost = recent.copy(id = "missing-host", host = null, lastConnectedAt = 4)
        val history = listOf(saved, recent, invalid, missingHost)

        assertEquals(saved, savedDiagnosticDevice(history, saved.id))
        assertEquals(recent, savedDiagnosticDevice(history, invalid.id))
        assertEquals(recent, savedDiagnosticDevice(history, null))
        assertEquals(null, savedDiagnosticDevice(listOf(invalid, missingHost), null))
    }

    @Test
    fun preservesAllValidSavedTcpPortsPerHostInHistoryOrder() {
        val devices = listOf(
            saved.copy(adbPort = 19881),
            saved.copy(adbPort = 19882),
            saved.copy(adbPort = 19881),
            saved.copy(adbPort = 0),
            saved.copy(adbPort = 19900, method = ConnectionMethod.WIRELESS_CODE),
            saved.copy(adbPort = 15555, host = "other.local"),
        )

        assertEquals(mapOf("tv.local" to listOf(19881, 19882), "other.local" to listOf(15555)), savedTcpAdbPorts(devices))
    }

    @Test
    fun preservesRuntimePortsRegardlessOfConnectionMethod() {
        val devices = listOf(
            saved,
            saved.copy(host = " tv.local ", runtimePort = 19882, method = ConnectionMethod.WIRELESS_QR),
            saved.copy(runtimePort = 19882),
            saved.copy(runtimePort = 65536),
            saved.copy(host = " ", runtimePort = 9876),
        )

        assertEquals(mapOf("tv.local" to listOf(19876, 19882)), savedRuntimePorts(devices))
    }

    @Test
    fun prefersDiscoveredPortThatMatchesSavedEndpoint() {
        val otherPort = service("TV.LOCAL", 9876)
        val savedEndpoint = service("TV.local", 19876)
        val entries = mergeDeviceList(listOf(saved), listOf(otherPort, savedEndpoint), emptyList(), null)

        assertEquals(savedEndpoint, entries.single().service)
    }

    @Test
    fun usesDiscoveredPortWhenSavedPortDoesNotRespond() {
        val otherAddress = service("192.168.1.10", 19876)
        val currentEndpoint = service("tv.local", 9876)
        val entries = mergeDeviceList(listOf(saved), listOf(otherAddress, currentEndpoint), emptyList(), null)

        assertEquals(currentEndpoint, entries.single().service)
    }

    @Test
    fun keepsWirelessPairingWhenTcpAdbIsAlsoDiscovered() {
        val tcp = DiscoveredAdbDevice("192.168.1.10", model = "TV", port = 15555)
        val wireless = DiscoveredAdbDevice(tcp.host, port = 30000, wireless = true)

        for (endpoints in listOf(listOf(tcp, wireless), listOf(wireless, tcp))) {
            val entry = mergeDeviceList(emptyList(), emptyList(), endpoints, null).single()
            assertEquals(tcp, entry.adbDevice)
            assertEquals(wireless, entry.wirelessEndpoint)
            assertEquals(true, entry.hasUnpairedWirelessEndpoint)
        }
    }

    @Test
    fun matchesManualAttemptToTheExactPortWhenDevicesShareAnAddress() {
        val other = DiscoveredService("Other TV", "TV.LOCAL", 19911, mapOf("id" to "other"))
        val attempt = saved.copy(id = "pending", runtimePort = other.port)
        val entries = mergeDeviceList(listOf(saved), listOf(service("tv.local", 19876), other), emptyList(), saved.id, attempt)

        assertEquals(null, entries.first().connectingName)
        assertEquals(other, entries.single { it.connectingName != null }.service)
    }

    @Test
    fun manualAttemptAtAnUnknownPortDoesNotMarkTheSavedOrDiscoveredDevice() {
        val discovered = service("tv.local", 19876)
        val attempt = saved.copy(id = "pending", runtimePort = 19912)
        val entries = mergeDeviceList(listOf(saved), listOf(discovered), emptyList(), saved.id, attempt)
        val pending = entries.single { it.connectingName != null }

        assertEquals(null, entries.first().connectingName)
        assertEquals(null, pending.service)
        assertEquals("tv.local", pending.host)
        assertEquals(19912, pending.connectingPort)
        assertEquals(1, mergeDeviceList(listOf(saved), listOf(discovered), emptyList(), saved.id).size)
    }

    @Test
    fun matchesASavedEndpointWithoutCurrentDiscovery() {
        val attempt = saved.copy(id = "pending", host = "TV.LOCAL")
        val entry = mergeDeviceList(listOf(saved), emptyList(), emptyList(), null, attempt).single()

        assertEquals(listOf(saved), entry.history)
        assertEquals(saved.runtimePort, entry.connectingPort)
    }

    @Test
    fun anonymousServicesAtDifferentPortsStaySelectableAsSeparateRows() {
        val first = DiscoveredService("First", "TV.local", 19876, emptyMap())
        val second = DiscoveredService("Second", "tv.local", 19911, emptyMap())
        val attempt = saved.copy(id = "pending", runtimePort = second.port)
        val entries = mergeDeviceList(listOf(saved), listOf(first, second), emptyList(), saved.id, attempt)

        assertEquals(listOf(first, second), entries.map { it.service })
        assertEquals(listOf(saved), entries.first().history)
        assertEquals(second, entries.single { it.connectingName != null }.service)
        assertEquals(2, entries.map { it.key }.distinct().size)
    }

    @Test
    fun identifiedServiceSupersedesAnonymousAdvertisementAtTheSameEndpoint() {
        val known = service("tv.local", 19876)
        val anonymous = DiscoveredService("Temporary name", "TV.local", 19876, emptyMap())
        val entries = mergeDeviceList(listOf(saved), listOf(anonymous, known), emptyList(), saved.id)
        assertEquals(known, entries.single().service)
    }

    @Test
    fun savedEndpointsAtDifferentPortsStaySeparateWhenDiscoveryStops() {
        val other = saved.copy(id = "other", name = "Other", runtimePort = 19911)
        val records = listOf(saved, other)
        val announced = DiscoveredService("Other", "TV.LOCAL", 19911, emptyMap())
        for (discovered in listOf(emptyList(), listOf(announced))) {
            val entries = mergeDeviceList(records, discovered, emptyList(), saved.id, other)
            assertEquals(listOf(listOf(saved), listOf(other)), entries.map { it.history })
            assertEquals(19911, entries.single { it.connectingName != null }.connectingPort)
            assertEquals(2, entries.map { it.key }.distinct().size)
        }
    }

    @Test
    fun separatesMultipleUnsavedTcpEndpointsAndTracksTheSelectedPort() {
        val first = DiscoveredAdbDevice("tv.local", port = 15555)
        val second = first.copy(port = 25555)
        val attempt = saved.copy(id = "pending", adbPort = second.port)
        val live = service("tv.local", 19876)
        for (discovered in listOf(emptyList(), listOf(live))) {
            val rows = mergeDeviceList(emptyList(), discovered, listOf(first, second), null, attempt)
            assertEquals(setOf(first, second), rows.mapNotNull { it.adbDevice }.toSet())
            assertEquals(second, rows.single { it.connectingName != null }.adbDevice)
            assertEquals(rows.size, rows.map { it.key }.distinct().size)
        }
    }

    @Test
    fun attachesTcpDiscoveryToTheMatchingSavedEndpointWhenRuntimeDiscoveryIsMissing() {
        val first = saved.copy(adbPort = 15555)
        val second = saved.copy(id = "other", runtimePort = 19911, adbPort = 25555)
        val tcp = DiscoveredAdbDevice("TV.LOCAL", port = 25555)
        val entries = mergeDeviceList(listOf(first, second), emptyList(), listOf(tcp), first.id)

        assertEquals(2, entries.size)
        assertEquals(null, entries.single { it.history == listOf(first) }.adbDevice)
        assertEquals(tcp, entries.single { it.history == listOf(second) }.adbDevice)

        val firstAdb = tcp.copy(port = 15555)
        val both = mergeDeviceList(listOf(first, second), emptyList(), listOf(tcp, firstAdb), first.id)
        assertEquals(2, both.size)
        assertEquals(firstAdb, both.single { it.history == listOf(first) }.adbDevice)
        assertEquals(tcp, both.single { it.history == listOf(second) }.adbDevice)
    }

    @Test
    fun attachesEachTcpEndpointWhenOneOrBothSavedServicesAreOnline() {
        val first = saved.copy(adbPort = 15555)
        val second = saved.copy(id = "other", runtimePort = 19911, adbPort = 25555)
        val firstAdb = DiscoveredAdbDevice("TV.LOCAL", port = 15555)
        val secondAdb = firstAdb.copy(port = 25555)
        val live = service("tv.local", 19876)
        val otherLive = DiscoveredService("Other TV", "tv.local", 19911, mapOf("id" to second.id))
        for (discovered in listOf(listOf(live), listOf(live, otherLive))) {
            val rows = mergeDeviceList(listOf(first, second), discovered, listOf(secondAdb, firstAdb), first.id)
            assertEquals(2, rows.size)
            assertEquals(firstAdb, rows.single { it.history == listOf(first) }.adbDevice)
            assertEquals(secondAdb, rows.single { it.history == listOf(second) }.adbDevice)
        }
    }

    @Test
    fun doesNotAttachAnOldAddressAdbEndpointToAMovedRuntime() {
        val record = saved.copy(adbPort = 15555)
        val moved = service("moved.local", record.runtimePort!!)
        val oldAdb = DiscoveredAdbDevice(record.host!!, port = 15555)
        val entries = mergeDeviceList(listOf(record), listOf(moved), listOf(oldAdb), record.id)

        assertEquals(2, entries.size)
        assertEquals(null, entries.single { it.service == moved }.adbDevice)
        assertTrue(entries.single { it.adbDevice == oldAdb }.history.isEmpty())
    }

    @Test
    fun keepsAnAmbiguousTcpDiscoverySeparateFromSavedEndpoints() {
        val first = saved.copy(adbPort = 15555)
        val second = saved.copy(id = "other", runtimePort = 19911, adbPort = 15555)
        val tcp = DiscoveredAdbDevice("TV.LOCAL", port = 15555)
        val entries = mergeDeviceList(listOf(first, second), emptyList(), listOf(tcp), first.id)

        assertEquals(3, entries.size)
        assertTrue(entries.single { it.adbDevice == tcp }.history.isEmpty())
    }

    @Test
    fun anonymousEndpointMatchesHistoryEvenWhenAnotherPortAdvertisesItsIdentity() {
        val anonymous = DiscoveredService("Unidentified", "TV.LOCAL", 19912, emptyMap())
        val identified = service("tv.local", 19911)
        val record = saved.copy(id = "other", host = "tv.local", runtimePort = 19912)
        val entries = mergeDeviceList(listOf(record), listOf(identified, anonymous), emptyList(), null)

        assertEquals(2, entries.size)
        assertEquals(listOf(record), entries.single { it.service == anonymous }.history)
        assertEquals(emptyList(), entries.single { it.service == identified }.history)
    }

    @Test
    fun identifiedEndpointWithDifferentIdentityNeverBorrowsSavedRecord() {
        val anonymous = DiscoveredService("Unidentified", "tv.local", 19911, emptyMap())
        val identified = service("tv.local", 19911)
        val record = saved.copy(id = "other", host = "tv.local", runtimePort = 19911)
        val entries = mergeDeviceList(listOf(record), listOf(anonymous, identified), emptyList(), null)

        assertEquals(2, entries.size)
        assertEquals(emptyList(), entries.single { it.service == identified }.history)
        assertEquals(null, entries.single { it.history == listOf(record) }.service)
    }

    private fun service(host: String, port: Int) = DiscoveredService("TV", host, port, mapOf("id" to "tv"))

    @Test
    fun identifiedLiveServiceRemainsFirstAfterRemovingItsSavedRecord() {
        val live = service("tv.local", 19876)
        val other = DiscoveredService("Earlier address", "a.local", 9876, mapOf("id" to "other"))
        val entries = mergeDeviceList(emptyList(), listOf(other, live), emptyList(), saved.id)

        assertEquals(live, entries.first().service)
        assertEquals(true, entries.first().matchesDeviceId(saved.id))
        assertEquals(false, entries.last().matchesDeviceId(saved.id))
        assertEquals(false, entries.first().matchesDeviceId(null))
    }
}
