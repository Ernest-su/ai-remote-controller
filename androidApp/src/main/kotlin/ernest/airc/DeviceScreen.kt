package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Devices(state: RemoteUiState, model: RemoteViewModel) {
    val draft = rememberDeviceConnectionDraft()
    val adbPort by draft.adbPort
    val runtimePort by draft.runtimePort
    val pairingCodeState = remember { mutableStateOf("") }
    var code by pairingCodeState
    var revealConnection by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.manualConnectionTarget) {
        state.manualConnectionTarget?.let { target ->
            draft.prefillTcp(target.host, target.adbPort, target.runtimePort)
            code = ""
            revealConnection++
            model.consumeManualConnectionTarget(target)
        }
    }
    val diagnostic by model.diagnostics.state.collectAsState()
    val runtimeSession by model.runtimeSession.collectAsState()
    val scanPort by rememberUpdatedState(connectionPortNumber(runtimePort) ?: 9876)
    val scanAdbPort by rememberUpdatedState(connectionPortNumber(adbPort) ?: 5555)
    state.qr?.let { qr ->
        val bitmap = remember(qr) { qr.bitmap().asImageBitmap() }
        WirelessPairingQrDialog(bitmap, model::cancelConnection)
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(model, lifecycle) {
        fun stopDeviceProbes() {
            model.cancelAdbScan()
            model.diagnostics.cancel()
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) model.scanAdbDevices(scanPort, scanAdbPort)
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) stopDeviceProbes()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            stopDeviceProbes()
        }
    }
    DevicesPage(Modifier.imePadding()) {
        ConnectionChannelsPanel(state, model)
        NearbyDevicesSection(
            deviceListEntries(state), state.adbScanning, state.adbScanStatus,
            refresh = { model.scanAdbDevices(scanPort, scanAdbPort) },
            scanDetails = state.adbScanDetails,
            discoveryError = (listOfNotNull(state.runtimeDiscoveryError) + state.adbDiscoveryErrors)
                .joinToString(" · ").ifBlank { null },
        ) { entry ->
            fun openWirelessPairing() {
                if (!draft.prefillWirelessPairing(entry)) return
                if (state.busy || state.reconnecting) model.cancelConnection()
                code = ""
                revealConnection++
            }
            UnifiedDeviceRow(
                entry, state,
                onConnect = {
                    val service = entry.service
                    val adb = entry.adbDevice
                    val tcpPort = adb?.takeUnless { it.wireless }?.port
                    when {
                        service != null -> model.discovered(service, tcpPort, entry.expectedRuntimeDeviceId)
                        entry.history.isNotEmpty() -> {
                            val saved = entry.history.first()
                            model.reconnect(if (saved.method == ConnectionMethod.TCP && tcpPort != null) saved.copy(adbPort = tcpPort) else saved)
                        }
                        adb?.wireless == true -> openWirelessPairing()
                        adb != null -> model.tcp(adb.host, adb.port, scanPort)
                    }
                },
                onRename = model::rename,
                onForget = model::forget,
                onWirelessPairing = ::openWirelessPairing,
            )
        }
        ManualDeviceConnectionForm(
            draft = draft,
            pairingCodeState = pairingCodeState,
            enabled = !state.busy,
            revealRequest = revealConnection,
            onLan = model::connectLan,
            onTcp = model::tcp,
            onPair = { pairing, targetPort ->
                model.pair(pairing.host, pairing.pairingPort, pairing.code, targetPort, pairing.connectionPort)
            },
            onQr = model::qr,
            onCheckAdb = model::checkAdb,
            inProgress = state.busy,
            hostAllowed = ::androidDeviceHostAllowed,
        )
        OperationDetails(state.output)
        val savedTargetId = if (state.reconnecting) state.connectingDevice?.id else state.selected
        val remembered = savedDiagnosticDevice(state.history, savedTargetId)
        DeviceDiagnosticsPanel(
            diagnostic, draft.diagnosticHost, runtimePort, runtimeSession?.host, runtimeSession?.port, !state.busy,
            model::diagnose, model.diagnostics::cancel, savedDevice = remembered, hostAllowed = ::androidDeviceHostAllowed,
        )
    }
}

private fun androidDeviceHostAllowed(address: String): Boolean = when {
    ':' in address -> runCatching { RuntimeConnection.url(address, 1, "/") }.isSuccess
    address.any { it.code > 127 } -> runCatching { java.net.IDN.toASCII(address) }
        .getOrNull()?.let(::isDeviceIpv4OrHostname) == true
    else -> isDeviceIpv4OrHostname(address)
}

@Composable
internal fun UnifiedDeviceRow(
    entry: DeviceListEntry,
    state: RemoteUiState,
    onConnect: () -> Unit,
    onRename: (String, String) -> Unit,
    onForget: (String) -> Unit,
    onWirelessPairing: (() -> Unit)? = null,
) = DeviceListRow(
    entry, connected = state.connected && entry.matchesDeviceId(state.selected),
    connecting = entry.isConnecting(state), scanning = state.adbScanning, managementEnabled = !state.busy,
    onConnect = onConnect, onRename = onRename, onForget = onForget, onWirelessPairing = onWirelessPairing,
)
