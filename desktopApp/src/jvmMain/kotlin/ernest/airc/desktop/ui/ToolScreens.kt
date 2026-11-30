package ernest.airc.desktop

import ernest.airc.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
fun DesktopApplications(state: DesktopState, controller: DesktopController, onDetails: ((String) -> Unit)? = null) {
    androidx.compose.runtime.LaunchedEffect(state.connected) {
        if (state.connected && state.apps.isEmpty() && !state.appsLoading && state.appsError == null) controller.listApps()
    }
    val iconRevision by controller.appIcons.revision.collectAsState()
    val installation by controller.appInstallation.state.collectAsState()
    val management by controller.appManagement.state.collectAsState()
    val cache by controller.appCache.state.collectAsState()
    val control by controller.appControl.state.collectAsState()
    ApplicationsPanel(state.apps, state.connected, state.appsLoading, state.appsError, state.output,
        controller::listApps, controller::openApp,
        onReadSizes = controller::listAppSizes,
        sizing = state.appsSizing,
        onDetails = onDetails,
        actionsBusy = control.busy || state.busy || state.submitting || management.busy || installation.busy || cache.busy,
        taskFeedbacks = appTaskFeedbacks(management, cache, installation),
        onUninstall = { controller.appManagement.uninstall(it, state.connected, controller::listApps) },
        onClearCache = if("apps.clear_cache" in state.tools) { { controller.appCache.prepare(it,state.connected && !management.busy && !installation.busy) } } else null,
        icon = { name -> androidx.compose.runtime.key(iconRevision) { ApplicationIcon(name, state.connected && "apps.icon" in state.tools, controller.appIcons.cached(name), controller.appIcons::load) } },
        management = {
            if("apps.clear_cache" in state.tools) AppCachePanel(cache,state.connected && !management.busy && !installation.busy,controller.appCache::confirm)
            AppManagementPanel(management, state.connected && !cache.busy && !installation.busy, controller.appManagement::confirm)
            AppInstallationPanel(installation, null, state.connected && !management.busy && !cache.busy,
                {}, controller.appInstallation::confirm, controller.appInstallation::cancel)
        })
}

@Composable
fun DesktopKeypad(state: DesktopState, controller: DesktopController) = androidx.compose.runtime.CompositionLocalProvider(LocalRemoteKeySender provides controller.remoteKeys) {
    DesktopRemoteKeyLifecycle(controller.remoteKeys)
    KeypadPanel(state.connected, state.output, controller::key)
}

@Composable
fun DesktopTouchpad(state: DesktopState, controller: DesktopController) =
    TouchpadPanel(state.connected, state.tools, state.touchBusy, state.output, controller::gesture)

@Composable
fun DesktopTextCommands(state: DesktopState, controller: DesktopController) {
    var draft by rememberSaveable { mutableStateOf("") }
    val feedback = state.feedback
    val feedbackError = feedback.phase == FeedbackPhase.ERROR
    val summary = if (feedback.text.isBlank()) "" else feedback.phase.label + "：" +
        if (feedbackError) feedback.text else if (state.submitting) "请等待指令执行" else "可展开查看操作详情"
    TextCommandsPage(
        draft, { draft = it }, state.connected, state.modelConfigured, state.submitting,
        state.output, summary, feedbackError,
        onSubmit = { observe ->
            if (controller.text(draft, observe)) {
                draft = ""
            }
        },
        onStop = controller::stopText,
    )
}

@Composable
fun DesktopDeviceInfo(state: DesktopState, controller: DesktopController) = PageContent(Modifier.testTag("device-info-page")) {
    val observation by controller.systemObservation.state.collectAsState()
    if("device.system_state" in state.tools)SystemObservationPanel(observation,state.connected&&!state.busy){controller.systemObservation.refresh(state.connected&&!state.busy)}
    val system by controller.systemActions.state.collectAsState()
    if("device.system_action" in state.tools || system.requiresVerification) SystemActionPanel(system,state.connected && state.uid == 0 && !state.busy,state.name,{controller.systemActions.prepare(it,state.connected && state.uid == 0 && !state.busy)},controller.systemActions::confirm)
    Panel {
        SectionTitle("当前设备")
        InfoRow("设备名称", state.name)
        InfoRow("连接地址", if (state.connected) "${state.host}:${state.port}" else "未连接")
        InfoRow("ADB 设备", state.serial ?: "未选择")
        InfoRow("服务版本", state.version ?: "未知")
        InfoRow("运行权限", when (state.uid) { 0 -> "root"; 2000 -> "ADB shell"; null -> "未知"; else -> "UID ${state.uid}" })
    }
    DeviceHardwarePanel(state.deviceInfo, state.connected && !state.busy, state.busy, null, controller::deviceInfo)
    OperationDetails(state.output)
}

@Composable
fun DesktopMediaControls(state: DesktopState, controller: DesktopController) {
    val control by controller.mediaControl.state.collectAsState()
    val available = state.connected && "media.status" in state.tools
    LaunchedEffect(available) { controller.mediaControl.refresh(available) }
    MediaControlPage(controller.mediaControl, control, state.connected, state.tools)
}
