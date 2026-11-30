package ernest.airc

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner


@Composable
internal fun DeviceInformation(state: RemoteUiState, model: RemoteViewModel) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) model.leaveDeviceInformation()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            model.leaveDeviceInformation()
        }
    }
    val observation by model.systemObservation.state.collectAsState()
    val system by model.systemActions.state.collectAsState()
    val session by model.runtimeSession.collectAsState()
    val device = state.history.find { it.id == state.selected }
    val activeSession = session.takeIf { state.connected }
    val canRefresh = state.connected && !state.busy
    val canRunSystemAction = canRefresh && state.runtimeUid == 0
    DeviceInformationPage(
        device = device.takeIf { state.connected },
        connected = state.connected,
        version = state.version.takeIf { state.connected },
        permission = runtimePermissionLabel(state),
        connectedName = activeSession?.deviceName,
        connectedId = activeSession?.deviceId,
        connectedHost = activeSession?.host,
        connectedPort = activeSession?.port,
        tools = state.tools,
        observation = observation,
        actions = system,
        canRefresh = canRefresh,
        canRunSystemAction = canRunSystemAction,
        systemActionTargetName = device?.visibleName ?: activeSession?.deviceName,
        hardware = state.deviceInfo,
        hardwareLoading = state.deviceInfoLoading,
        hardwareError = state.deviceInfoError,
        refreshObservation = { model.systemObservation.refresh(canRefresh) },
        prepareAction = { model.systemActions.prepare(it, canRunSystemAction) },
        confirmAction = model.systemActions::confirm,
        refreshHardware = model::refreshDeviceInfo,
    )
}
