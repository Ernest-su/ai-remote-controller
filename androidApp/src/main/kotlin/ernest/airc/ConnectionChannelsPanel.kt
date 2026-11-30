package ernest.airc

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

@Composable
internal fun ConnectionChannelsPanel(state: RemoteUiState, model: RemoteViewModel) {
    val adb by model.adbStatus.collectAsState()
    ConnectionStatusSummary(
        connected = state.connected,
        connecting = state.manuallyConnectingRemote,
        reconnecting = state.reconnecting,
        adbConnected = adb == "已连接",
        cancellable = state.busy || state.reconnecting,
        cancel = model::cancelConnection,
        status = state.status,
        disconnect = model::disconnect,
        checkingAdb = state.checkingAdb,
    )
}
