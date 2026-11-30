package ernest.airc

import androidx.compose.runtime.*
import java.text.DateFormat
import java.util.Date
import java.util.UUID

@Composable
internal fun QuickRoutinesPanel(state: RemoteUiState, model: RemoteViewModel, onClose: () -> Unit) {
    val run by model.quickRoutines.state.collectAsState()
    val executions by model.quickRoutines.history.collectAsState()
    val iconRevision by model.appIcons.revision.collectAsState()
    val device = state.selected
    val deviceName = state.history.find { it.id == device }?.visibleName
    QuickRoutineLibrary(
        device, deviceName, state.connected, state.routines, state.apps, state.shortcuts.favorites,
        state.appsLoading, state.appsError, run, executions, model::listApps,
        saveRoutine = { model.saveRoutine(it, device) }, removeRoutine = { model.removeRoutine(it, device) },
        start = { model.quickRoutines.start(it, state.connected, device, deviceName) },
        pause = model.quickRoutines::pause, resume = model.quickRoutines::resume, cancel = model.quickRoutines::cancel,
        newId = { UUID.randomUUID().toString() },
        executionTime = { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(it)) },
        onClose = onClose,
        appIcon = { packageName ->
            key(iconRevision) { ApplicationIcon(packageName, state.connected && "apps.icon" in state.tools,
                model.appIcons.cached(packageName), model.appIcons::load) }
        },
        onPin = { model.pinLauncher("routine", it.id, it.name) },
    )
}
