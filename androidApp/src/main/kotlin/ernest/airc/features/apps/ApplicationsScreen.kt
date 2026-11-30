package ernest.airc

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

@Composable
internal fun Applications(state: RemoteUiState, model: RemoteViewModel, onDetails: ((String) -> Unit)? = null) {
    val session by model.runtimeSession.collectAsState()
    val iconRevision by model.appIcons.revision.collectAsState()
    val installation by model.appInstallation.state.collectAsState()
    val management by model.appManagement.state.collectAsState()
    val cache by model.appCache.state.collectAsState()
    val control by model.appControl.state.collectAsState()
    ApplicationsPanel(state.apps, state.connected, state.appsLoading, state.appsError, state.output,
        model::listApps, model::openApp,
        onReadSizes = if ("task.progress" in state.tools) model::listAppSizes else null,
        sizing = state.appsSizing,
        session = session?.takeIf { it.deviceId == state.selected },
        onDetails = onDetails,
        favorites = state.shortcuts.favorites,
        onFavorite = { name -> model.updateShortcuts { it.toggle(name) } },
        actionsBusy = control.busy || state.busy || state.submitting || management.busy || installation.busy || cache.busy,
        taskFeedbacks = appTaskFeedbacks(management, cache, installation),
        onUninstall = if ("apps.uninstall" in state.tools) {
            { packageName -> model.appManagement.uninstall(packageName, state.connected, model::listApps) }
        } else null,
        onClearCache = if("apps.clear_cache" in state.tools) { { model.appCache.prepare(it,state.connected && !management.busy && !installation.busy) } } else null,
        icon = { name -> androidx.compose.runtime.key(iconRevision) { ApplicationIcon(name, state.connected && "apps.icon" in state.tools, model.appIcons.cached(name), model.appIcons::load) } },
        management = {
            if("apps.clear_cache" in state.tools) AppCachePanel(cache,state.connected && !management.busy && !installation.busy,model.appCache::confirm)
            AppManagementPanel(management, state.connected && !cache.busy && !installation.busy, model.appManagement::confirm)
            AppInstallationPanel(installation, null, state.connected && !management.busy && !cache.busy,
                {}, model.appInstallation::confirm, model.appInstallation::cancel)
        })
}
