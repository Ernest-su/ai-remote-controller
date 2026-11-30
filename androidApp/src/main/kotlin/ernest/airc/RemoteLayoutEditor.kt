package ernest.airc

import androidx.compose.runtime.Composable

@Composable
internal fun RemoteLayoutEditor(state: RemoteUiState, model: RemoteViewModel, close: () -> Unit) {
    RemoteLayoutEditorPanel(
        deviceId = state.selected,
        deviceName = state.history.find { it.id == state.selected }?.visibleName,
        layout = state.remoteLayout,
        apps = state.apps,
        connected = state.connected,
        appsLoading = state.appsLoading,
        appsError = state.appsError,
        refreshApps = model::listApps,
        saveLayout = { model.saveRemoteLayout(it, state.selected) },
        close = close,
    )
}
