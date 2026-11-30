package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalContext

@Composable
internal fun TextCommands(state: RemoteUiState, model: RemoteViewModel) {
    val draft by model.commandDraft.collectAsState()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val feedback = state.feedback
    val feedbackError = feedback.phase == FeedbackPhase.ERROR
    TextCommandsPage(
        draft.text, model::updateCommandDraft, state.connected, state.modelConfigured, state.submitting,
        state.output, feedback.commandSummary(state.submitting), feedbackError,
        onSubmit = { observe ->
            if (model.text(draft.text, observe)) {
                focus.clearFocus()
                keyboard?.hide()
            }
        },
        onStop = model::stopText,
        modifier = Modifier.imePadding(),
    )
}

@Composable
internal fun ServiceSettings(state: RemoteUiState, model: RemoteViewModel, openDevices: () -> Unit) {
    val context = LocalContext.current
    val session by model.runtimeSession.collectAsState()
    val target = state.history.firstOrNull { it.id == state.selected }
    val hasAdb = target?.hasAdbManagementEndpoint == true
    val onlineRelease by model.onlineRuntimeRelease.collectAsState()
    val canManage = hasAdb && !state.busy && !onlineRelease.checking
    ServiceManagementPage(
        state.version.takeIf { state.connected }, canManage, state.output, "安装 / 更新服务", { model.deployRuntime() },
        query = model::serviceStatus, restart = model::restartService, stop = model::stopService,
        progress = if (onlineRelease.checking) "正在检查在线版本…" else state.status.takeIf { state.busy },
        cancel = when {
            onlineRelease.checking -> model::cancelOnlineRuntimeReleaseCheck
            state.busy -> model::cancelConnection
            else -> null
        },
        targetName = target?.visibleName ?: session?.let { it.deviceName ?: it.host },
        needsAdb = !hasAdb,
        openDevices = openDevices,
    ) {
        OnlineServiceReleaseActions(
            !state.busy && !onlineRelease.checking, onlineRelease.message, model::checkOnlineRuntimeRelease, canManage,
            (model::deployCheckedRuntimeRelease).takeIf { onlineRelease.verified != null },
            onOpenRepository = { ProjectWebActivity.open(context, RuntimeReleaseSource.GITHUB_REPOSITORY) },
        )
    }
}

internal fun runtimePermissionLabel(state: RemoteUiState): String =
    runtimePermissionLabel(state.runtimeUid.takeIf { state.connected })

@Composable
internal fun PermissionSettings(state: RemoteUiState, model: RemoteViewModel) {
    RuntimePermissionsPage(
        runtimePermissionLabel(state), state.preferRoot, !state.busy && !state.savingRootPreference, model::setPreferRoot,
        output = state.output,
        feedback = state.rootPreferenceFeedback,
    )
}

@Composable
internal fun HelpScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    MobileProjectHelp { ProjectWebActivity.open(context, ProjectLinks.DOCUMENTATION) }
}

@Composable
internal fun AboutScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    ProjectAbout("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})") {
        ProjectWebActivity.open(context, ProjectLinks.DOCUMENTATION)
    }
}
