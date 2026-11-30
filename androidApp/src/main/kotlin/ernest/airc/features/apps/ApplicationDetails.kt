package ernest.airc

import androidx.compose.runtime.*

@Composable
fun ApplicationDetails(packageName: String, state: RemoteUiState, model: RemoteViewModel, onRemoved: () -> Unit) {
    val control by model.appControl.state.collectAsState()
    val cache by model.appCache.state.collectAsState()
    val management by model.appManagement.state.collectAsState()
    val installation by model.appInstallation.state.collectAsState()
    val otherBusy = state.busy || state.submitting || cache.busy || management.busy || installation.busy
    val session by model.runtimeSession.collectAsState()
    val canConfirm = state.connected && !control.busy && !installation.busy
    ApplicationDetailsPage(
        packageName, session, state.connected, state.tools,
        model.appControl, control, model.appCache, cache, model.appManagement, management, otherBusy,
        canConfirmCache = canConfirm && !management.busy,
        canConfirmManagement = canConfirm && !cache.busy,
        onOpen = { model.openApp(packageName) },
        onCache = { model.appCache.prepare(packageName, state.connected && !otherBusy && !control.busy) },
        onUninstall = {
            model.appManagement.uninstall(packageName, state.connected && !otherBusy && !control.busy) {
                model.appControl.clear()
                model.listApps()
                onRemoved()
            }
        },
        onReloadApps = model::listApps,
    )
}
