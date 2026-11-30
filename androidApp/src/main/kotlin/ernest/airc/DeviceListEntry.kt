package ernest.airc

internal fun DeviceListEntry.isConnecting(state: RemoteUiState): Boolean =
    connectingName != null && (!state.connected || !matchesDeviceId(state.selected))

internal fun deviceListEntries(state: RemoteUiState): List<DeviceListEntry> =
    mergeDeviceList(state.history, state.discovered + state.probedServices, state.adbDevices, state.selected,
        state.connectingDevice?.takeIf { state.busy || state.reconnecting })
