package ernest.airc

import org.junit.Assert.*
import org.junit.Test

class DeviceListEntryTest {
    private fun device(id: String, host: String, time: Long) = RememberedDevice(id, "TV", ConnectionMethod.TCP,
        host = host, adbPort = 5555, lastConnectedAt = time)

    @Test fun wirelessPairingPrefillKeepsTcpDraftAndChoosesRuntimePort() {
        val host = "192.0.2.15"
        val saved = device("saved", host, 1).copy(runtimePort = 19882)
        val wireless = DiscoveredAdbDevice(host, port = 44321, wireless = true)
        val service = DiscoveredService("Runtime", host, 19883, emptyMap())
        val entry = DeviceListEntry(host, listOf(saved), service, wireless)
        val draft = DeviceConnectionDraft(adbPort = "15555", pairingPort = "12345")

        assertTrue(draft.prefillWirelessPairing(entry))
        assertEquals(ConnectionMethod.WIRELESS_CODE, draft.method.value)
        assertEquals(host, draft.host.value)
        assertEquals("44321", draft.wirelessPort.value)
        assertEquals("", draft.pairingPort.value)
        assertEquals("15555", draft.adbPort.value)
        assertEquals("19883", draft.runtimePort.value)
        assertTrue(draft.expanded.value)

        assertTrue(draft.prefillWirelessPairing(entry.copy(service = null)))
        assertEquals("19882", draft.runtimePort.value)
        val wirelessOnly = entry.copy(service = null, history = emptyList())
        draft.runtimePort.value = "19955"
        assertTrue(draft.prefillWirelessPairing(wirelessOnly))
        assertEquals("19955", draft.runtimePort.value)

        draft.runtimePort.value = "65536"
        assertTrue(draft.prefillWirelessPairing(wirelessOnly))
        assertEquals("9876", draft.runtimePort.value)
        assertFalse(draft.prefillWirelessPairing(entry.copy(adbDevice = null, wirelessEndpoint = null)))
        assertEquals("9876", draft.runtimePort.value)
    }
    @Test fun combinesThreeSourcesAndPreservesHistoricalIdentities() {
        val history = listOf(device("old", "192.168.68.223", 1), device("new", "192.168.68.223", 2), device("other", "192.168.68.59", 3))
        val service = DiscoveredService("Runtime", "192.168.68.223", 9876, emptyMap())
        val rows = deviceListEntries(RemoteUiState(history = history, discovered = listOf(service), adbDevices = listOf(DiscoveredAdbDevice("192.168.68.223")), selected = "old"))
        assertEquals(2, rows.size)
        assertEquals("192.168.68.223", rows.first().host)
        assertEquals(listOf("new", "old"), rows.first().history.map { it.id })
        assertEquals(service, rows.first().service)
        assertNotNull(rows.first().adbHost)
    }
    @Test fun discoveredPortOverridesStaleSavedPortAfterMerging() {
        val saved = device("saved", "192.168.68.225", 1)
        val found = DiscoveredAdbDevice(saved.host!!, model = "Box", port = 65533)
        val state = RemoteUiState(history = listOf(saved), adbDevices = listOf(found))
        val row = deviceListEntries(state).single()
        assertEquals(65533, row.adbPort)
        assertEquals(5555, deviceListEntries(state.copy(adbDevices = emptyList())).single().adbPort)
    }
    @Test fun adbOnlyDevicesAppearBeforeSavedOfflineRows() {
        val rows = deviceListEntries(RemoteUiState(history = listOf(device("old", "192.168.68.59", 1)), adbDevices = listOf(DiscoveredAdbDevice("192.168.68.223"))))
        assertEquals("192.168.68.223", rows.first().host)
        assertTrue(rows.first().history.isEmpty())
        assertNull(rows.first().service)
    }
    @Test fun savedDeviceMovesWithItsIdentityAndReusedAddressBelongsToNewDevice() {
        val old = device("old", "192.0.2.1", 1).copy(displayName = "客厅电视")
        val replacement = DiscoveredService("New TV", "192.0.2.1", 9876, mapOf("id" to "replacement"))
        val moved = DiscoveredService("Old TV", "192.0.2.2", 9876, mapOf("id" to old.id))
        val state = RemoteUiState(history = listOf(old), discovered = listOf(replacement, moved),
            adbDevices = listOf(DiscoveredAdbDevice(replacement.host)), selected = old.id)
        val rows = deviceListEntries(state)
        assertEquals(2, rows.size)
        assertEquals(moved, rows.first().service)
        assertEquals("客厅电视", rows.first().name)
        assertNull(rows.first().adbDevice)
        assertEquals(replacement, rows.last().service)
        assertTrue(rows.last().history.isEmpty())
        assertNotNull(rows.last().adbDevice)
        val offline = deviceListEntries(state.copy(discovered = listOf(replacement)))
        assertEquals(2, offline.size)
        assertNull(offline.first().service)
        assertNull(offline.first().adbDevice)
        assertEquals(replacement, offline.last().service)
        assertNotNull(offline.last().adbDevice)
    }
    @Test fun adbRowsUseModelsAndDistinctAddressFallbacks() {
        val rows = deviceListEntries(RemoteUiState(adbDevices = listOf(
            DiscoveredAdbDevice("192.0.2.1", model = "Living Room TV"),
            DiscoveredAdbDevice("192.0.2.2"), DiscoveredAdbDevice("192.0.2.3"))))
        assertEquals(listOf("Living Room TV", "Android 设备 · 192.0.2.2", "Android 设备 · 192.0.2.3"), rows.map { it.name })
    }
    @Test fun savedNamesAndServiceNamesTakePriorityOverAdbModel() {
        val saved = device("saved", "192.0.2.1", 1).copy(displayName = "客厅电视")
        val adb = DiscoveredAdbDevice("192.0.2.1", model = "Hardware model")
        val service = DiscoveredService("Runtime", adb.host, 9876, mapOf("name" to "Service name"))
        assertEquals("客厅电视", deviceListEntries(RemoteUiState(history = listOf(saved), discovered = listOf(service), adbDevices = listOf(adb))).single().name)
        assertEquals("Service name", deviceListEntries(RemoteUiState(discovered = listOf(service), adbDevices = listOf(adb))).single().name)
        assertEquals("Hardware model", deviceListEntries(RemoteUiState(discovered = listOf(service.copy(name = "", attributes = mapOf("name" to " "))), adbDevices = listOf(adb))).single().name)
    }
    @Test fun anExistingConnectionDoesNotHideAnotherPendingTarget() {
        val current = device("current", "192.0.2.10", 1)
        val target = device("pending", "192.0.2.11", 2)
        val state = RemoteUiState(
            history = listOf(current), selected = current.id, connected = true, busy = true, connectingDevice = target,
        )

        val rows = deviceListEntries(state)
        assertFalse(rows.single { it.host == current.host }.isConnecting(state))
        assertTrue(rows.single { it.host == target.host }.isConnecting(state))
        assertFalse(deviceListEntries(state.copy(connectingDevice = current)).single().isConnecting(state))
        assertEquals(1, deviceListEntries(state.copy(busy = false)).size)
        val announced = DiscoveredService("Current", "192.0.2.12", 9876, mapOf("id" to current.id))
        val withoutHistory = state.copy(history = emptyList(), discovered = listOf(announced), connectingDevice = current)
        val currentRow = deviceListEntries(withoutHistory).single()
        assertEquals(announced.host, currentRow.host)
        assertFalse(currentRow.isConnecting(withoutHistory))
    }

    @org.junit.Test fun pendingUnsavedTargetAppearsAndDoesNotMarkPreviousSelection() {
        val old=device("old","192.0.2.10",1)
        val target=device("pending","192.0.2.11",2)
        val state=RemoteUiState(history=listOf(old), selected=old.id, reconnecting=true, connectingDevice=target)
        val rows=deviceListEntries(state)
        val pending=rows.single { it.host==target.host }
        assertTrue(pending.isConnecting(state))
        assertEquals(target.visibleName,pending.name)
        assertTrue(pending.history.isEmpty())
        assertFalse(rows.single { it.host==old.host }.isConnecting(state))
        assertEquals(1,deviceListEntries(state.copy(reconnecting=false,connectingDevice=null)).size)
    }
}
