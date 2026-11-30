package ernest.airc.harmony

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import ernest.airc.*
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HarmonyRemoteApp() {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val status by HarmonyTransport.status.collectAsState()
    val savedDevices by HarmonyDeviceHistory.state.collectAsState()
    val historyLoaded by HarmonyDeviceHistory.isLoaded.collectAsState()
    val discoveredDevices by HarmonyDeviceDiscovery.state.collectAsState()
    val notice by HarmonyTransport.notice.collectAsState()
    val reconnectTarget by HarmonyTransport.reconnectTarget.collectAsState()
    val reconnecting = reconnectTarget != null
    val connected = status != null
    val pageActive by harmonyPageActive.collectAsState()
    val backgroundGeneration by harmonyPageHideGeneration.collectAsState()
    val theme by harmonyTheme.collectAsState()
    val keepAwake by harmonyKeepAwake.collectAsState()
    val keyHaptics by harmonyKeyHaptics.collectAsState()
    val volumeKeys by harmonyVolumeKeys.collectAsState()
    val haptics = remember(scope) {
        RemoteHapticPlayback(
            scope,
            available = { harmonyPageActive.value && harmonyKeyHaptics.value },
            amplitudeControl = false,
            pulse = { duration, _ -> dispatch("", "key-haptics-pulse", duration.toString()) },
            cancel = { dispatch("", "key-haptics-stop", "") },
        )
    }
    DisposableEffect(haptics, pageActive, keyHaptics) {
        onDispose { haptics.stop() }
    }
    val version by harmonyVersion.collectAsState()
    val catalog = remember(scope) { HarmonyCatalog(scope) }
    val catalogState by catalog.state.collectAsState()
    val catalogDelivery = remember(scope) { HarmonyCatalogDelivery(scope) }
    val catalogDeliveryState by catalogDelivery.state.collectAsState()
    val catalogInstallationState by catalogDelivery.installationState.collectAsState()
    val applicationTools = status?.tools.orEmpty()
    val appShortcuts by harmonyAppShortcuts.collectAsState()
    var lastAppDeviceId by rememberSaveable { mutableStateOf<String?>(null) }
    var showQuickRoutines by rememberSaveable { mutableStateOf(false) }
    var routineBackRequest by remember { mutableIntStateOf(0) }
    val quickRoutines = remember(scope) { HarmonyRoutines(scope) }
    val routineDefinitions by quickRoutines.definitions.collectAsState()
    val routineController by quickRoutines.controller.collectAsState()
    LaunchedEffect(quickRoutines) { quickRoutines.load() }
    var showTvText by rememberSaveable { mutableStateOf(false) }
    var requestTvEditorFocus by remember { mutableStateOf(false) }
    LaunchedEffect(showTvText) { if (!showTvText) requestTvEditorFocus = false }
    val incomingShare by harmonyIncomingShare.collectAsState()
    var showIncomingShare by remember { mutableStateOf(false) }
    var requestedTaskForm by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(incomingShare) { showIncomingShare = incomingShare != null }
    var shareFileError by remember(incomingShare) { mutableStateOf<String?>(null) }
    val tvText = remember(scope) { HarmonyTvText(scope) }
    val tvTextState by tvText.state.collectAsState()
    var showLayoutEditor by rememberSaveable { mutableStateOf(false) }
    var layoutBackRequest by remember { mutableIntStateOf(0) }
    val layouts by harmonyRemoteLayouts.collectAsState()
    var showQuickApps by rememberSaveable { mutableStateOf(false) }
    var quickMenuOpen by remember { mutableStateOf(false) }
    val appDeviceId = status?.deviceId ?: lastAppDeviceId
    val shortcuts = appDeviceId?.let(appShortcuts::get) ?: AppShortcuts()
    val homeLayout = appDeviceId?.let(layouts::get) ?: RemoteLayout()
    LaunchedEffect(appDeviceId) {
        appDeviceId?.let { deviceId ->
            lastAppDeviceId = deviceId
            if (deviceId !in appShortcuts) dispatch(deviceId, "app-shortcuts-load", "")
            if (deviceId !in layouts) dispatch(deviceId, "remote-layout-load", "")
        }
    }
    val applicationSession by HarmonyTransport.sessions.collectAsState()
    val appManagement = remember(scope, applicationSession) { AppManagementController(scope, HarmonyTransport) }
    val appCache = remember(scope, applicationSession) { AppCacheController(scope, HarmonyTransport) }
    val appControl = remember(scope, applicationSession) { AppControlController(scope, HarmonyTransport) }
    val appManagementState by key(appManagement) { appManagement.state.collectAsState() }
    val appCacheState by key(appCache) { appCache.state.collectAsState() }
    val appControlState by key(appControl) { appControl.state.collectAsState() }
    DisposableEffect(appManagement, appCache, appControl) {
        onDispose {
            appManagement.clear()
            appCache.clear()
            appControl.clear()
        }
    }
    var requestedPlaybackForm by remember(applicationSession) { mutableStateOf(false) }
    LaunchedEffect(applicationSession, status?.deviceId) { tvText.syncTarget() }
    var phonePasteId by remember { mutableStateOf<String?>(null) }
    var phonePasteSession by remember { mutableStateOf<String?>(null) }
    val phonePasteResult by harmonyPhonePasteResult.collectAsState()
    LaunchedEffect(phonePasteResult) {
        val response = phonePasteResult ?: return@LaunchedEffect
        harmonyPhonePasteResult.value = null
        if (phonePasteId != response.id) return@LaunchedEffect
        phonePasteId = null
        if (phonePasteSession == HarmonyTransport.sessionKey) {
            response.text?.let(tvText::edit)
            response.error?.let(tvText::pasteError)
        }
        phonePasteSession = null
    }
    var homeControlError by remember(scope) { mutableStateOf<String?>(null) }
    val remoteVolume = remember(scope) {
        RemoteVolumeController(scope, harmonyHomeControlTargets("media.volume")) { homeControlError = it }
    }
    val screenPower = remember(scope) {
        ScreenPowerController(scope, harmonyHomeControlTargets("screen.power")) { homeControlError = it }
    }
    val homeVolume by remoteVolume.state.collectAsState()
    val volumeSetting by remoteVolume.setting.collectAsState()
    val screenOn by screenPower.state.collectAsState()
    val screenBusy by screenPower.busy.collectAsState()

    var selectedApplication by rememberSaveable { mutableStateOf<String?>(null) }
    val urlDownloads = remember(scope) {
        UrlDownloadController(scope, ::parseHarmonyDownloadAddress, HarmonyTransport::fileActionTarget) { _, _ ->
            error("No URL download target")
        }
    }
    val urlState by urlDownloads.state.collectAsState()
    val urlAvailable = connected && "files.download_url" in applicationTools
    val downloads = remember(scope) { HarmonyFileDownloadController(scope) }
    val downloadState by downloads.state.collectAsState()
    val uploads = remember(scope) { HarmonyFileUploads(scope) }
    val uploadState by uploads.state.collectAsState()
    DisposableEffect(uploads) { onDispose { uploads.clear() } }
    val uploadSources by uploads.sources.collectAsState()
    val selectingUpload by uploads.selecting.collectAsState()
    val batchDownloads = remember(scope) { HarmonyBatchDownloads(scope) }
    val batchDownloadState by batchDownloads.state.collectAsState()
    DisposableEffect(batchDownloads) { onDispose { batchDownloads.clear() } }
    val folderExport by harmonyFolderExport.collectAsState()
    val fileDeletion = remember(scope) { FileDeletionController(scope, HarmonyTransport::fileActionTarget) }
    val deletionState by fileDeletion.state.collectAsState()
    val storage = remember(scope) { StorageAnalysisController(scope, HarmonyTransport) }
    val storageState by storage.state.collectAsState()
    val storageSupported = setOf("storage.analyze", "task.progress", "task.cancel").all { it in applicationTools }
    val files = remember(scope, applicationSession) {
        FileBrowserController(scope, HarmonyTransport) { _, _ -> error("No file browser target") }
    }
    val fileState by key(files) { files.state.collectAsState() }
    DisposableEffect(files) {
        onDispose { files.clear() }
    }
    val pageState = rememberSaveableStateHolder()
    val textFiles = remember(scope) { HarmonyTextFiles(scope) }
    val textFileState by textFiles.state.collectAsState()
    val textSaveState by textFiles.saveState.collectAsState()
    var textBackRequest by remember { mutableIntStateOf(0) }
    val fileSelectionBack = remember { mutableStateOf<(() -> Unit)?>(null) }
    val managementBackStack = remember { ManagementBackStack() }
    val filePreviewAvailable = filePreviewSupported(applicationTools)
    val fileAvailable = connected && "files.list" in applicationTools
    val fileTransferAvailable = fileAvailable && fileTransferSupported(applicationTools)
    val apkInspection = remember(scope) {
        ApkInspectionController(scope, HarmonyTransport) { _, _ -> error("No APK inspection target") }
    }
    val apkState by apkInspection.state.collectAsState()
    val installation = remember(scope) { TargetAppInstallationController(scope, HarmonyTransport::appInstallationTarget) }
    val installationState by installation.state.collectAsState()
    val apkAvailable = fileAvailable && setOf("apps.apk_info", "task.progress", "task.cancel").all { it in applicationTools }
    val installAvailable = apkAvailable && setOf("apps.install", "apps.info").all { it in applicationTools }
    val fileMedia = remember(scope) {
        FileMediaController(scope, { HarmonyTransport.fileBrowserTarget()::request }) { _, _ ->
            error("No file media target")
        }
    }
    val fileMediaState by fileMedia.state.collectAsState()
    val fileMediaAvailable = fileAvailable && "media.players" in applicationTools && "media.open" in applicationTools
    val canPublishMedia = setOf("media.publish", "media.release", "task.progress", "task.cancel")
        .all { it in applicationTools }
    val preview = remember(scope) { ScreenPreviewController(scope, HarmonyTransport::previewTarget) }
    var mirrorFullscreen by remember { mutableStateOf(false) }
    var previewFullscreen by remember { mutableStateOf(false) }
    val screenshots = remember(scope) { ScreenshotController(scope, HarmonyTransport::screenshot) }
    val screenshotState by screenshots.state.collectAsState()
    val decodedScreenshot = rememberScreenshotImage(screenshotState.png) { Image.makeFromEncoded(it).toComposeImageBitmap() }
    val mouse = remember(scope) { MouseController(scope, HarmonyTransport::toolWriter) }
    val gamepad = remember(scope) {
        VirtualGamepadController(
            scope, request = { _, _ -> error("No gamepad target") },
            targetFactory = HarmonyTransport::gamepadTarget,
        )
    }
    val gamepadState by gamepad.state.collectAsState()
    val gamepadEnabled = gamepadAvailable(connected, status?.tools.orEmpty())
    val schedules = remember(scope) { ScheduleController(scope, HarmonyTransport) }
    val mediaController = remember(scope, applicationSession) { MediaControlController(scope, HarmonyTransport) }
    val mediaState = key(mediaController) { mediaController.state.collectAsState().value }
    DisposableEffect(mediaController) {
        onDispose { mediaController.clear() }
    }
    val mediaTools = status?.tools.orEmpty()
    val mediaAvailable = "media.status" in mediaTools
    val modelProfiles by produceState<HarmonyModelProfile?>(null, scope) {
        value = HarmonyModelProfile.load(scope)
    }
    val navigation = rememberRemoteNavigationState()
    val page = navigation.page
    val holdScreenOn = remoteScreenShouldStayOn(page, keepAwake, connected, pageActive)
    DisposableEffect(holdScreenOn) {
        if (holdScreenOn) dispatch("", "keep-screen-on", "true")
        onDispose { if (holdScreenOn) dispatch("", "keep-screen-on", "false") }
    }
    val connectionDraft = rememberDeviceConnectionDraft()
    var host by connectionDraft.host
    var port by connectionDraft.runtimePort
    var adbPort by connectionDraft.adbPort
    var pairingPort by connectionDraft.pairingPort
    var wirelessPort by connectionDraft.wirelessPort
    var connectionExpanded by connectionDraft.expanded
    var connectionMethod by connectionDraft.method
    fun refreshDevices() = HarmonyDeviceDiscovery.start(
        connectionPortNumber(port) ?: 9876,
        connectionPortNumber(adbPort) ?: 5555,
        savedDevices,
    )
    val showDeviceDiscovery = pageActive && page == RemotePage.DEVICES
    val discoverRecovery = pageActive && !showDeviceDiscovery && reconnectTarget != null
    DisposableEffect(showDeviceDiscovery, discoverRecovery, backgroundGeneration) {
        when {
            showDeviceDiscovery -> refreshDevices()
            discoverRecovery -> HarmonyDeviceDiscovery.startRecovery()
        }
        onDispose { HarmonyDeviceDiscovery.stop() }
    }
    var adbBusy by remember { mutableStateOf(false) }
    var checkingAdb by remember { mutableStateOf(false) }
    var deviceAdbJob by remember { mutableStateOf<Job?>(null) }
    var deviceConnectionCommitting by remember { mutableStateOf(false) }
    var adbStatus by remember { mutableStateOf("") }
    var serviceOperation by remember { mutableStateOf<Job?>(null) }
    var serviceChanging by remember { mutableStateOf(false) }
    var savingRootPreference by remember { mutableStateOf(false) }
    var rootPreferenceFeedback by remember { mutableStateOf("") }
    var lastServiceDeviceId by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by rememberSaveable(stateSaver = Saver<CommandDraft, String>(
        save = { it.text }, restore = { CommandDraft(it) },
    )) { mutableStateOf(CommandDraft()) }
    fun editCommandDraft(value: String) { draft = draft.edit(value) }
    var result by remember { mutableStateOf("") }
    var deviceConnectionResult by remember { mutableStateOf("") }
    var taskFeedback by remember(applicationSession) { mutableStateOf(RemoteFeedback()) }
    var connection by remember { mutableStateOf<Job?>(null) }
    var deviceSwitch by remember { mutableStateOf<Job?>(null) }
    var startupConnectionAttempted by remember { mutableStateOf(false) }
    var pendingDevice by remember { mutableStateOf<RememberedDevice?>(null) }
    var pendingDeviceName by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }
    var textSession by remember { mutableStateOf<String?>(null) }
    var stopTextRequest by remember { mutableStateOf<Job?>(null) }
    var touchBusy by remember(status?.deviceId) { mutableStateOf(false) }
    var touchOutput by remember(status?.deviceId) { mutableStateOf("") }
    var apps by remember(applicationSession) { mutableStateOf(emptyList<InstalledApp>()) }
    val iconGate = remember { Semaphore(2) }
    val appIcons = remember(applicationSession) { linkedMapOf<Pair<String, String?>, ByteArray>() }
    val iconVersions = remember(apps) { apps.associate { it.packageName to it.cacheKey } }
    val appIcon: @Composable (String) -> Unit = { packageName ->
        val session = applicationSession
        val identity = packageName to iconVersions[packageName]
        androidx.compose.runtime.key(session, identity) {
            ApplicationIcon(packageName, session != null && pageActive && "apps.icon" in applicationTools, appIcons[identity]) {
                iconGate.withPermit {
                    appIcons[identity] ?: HarmonyTransport.appIcon(checkNotNull(session), packageName, identity.second).also { bytes ->
                        if (appIcons.size >= 96) appIcons.remove(appIcons.keys.first())
                        appIcons[identity] = bytes
                    }
                }
            }
        }
    }

    var loading by remember(applicationSession) { mutableStateOf(false) }
    var sizing by remember(applicationSession) { mutableStateOf(false) }
    var appsJob by remember(applicationSession) { mutableStateOf<Job?>(null) }
    var deviceInfo by remember(applicationSession) { mutableStateOf<DeviceInfo?>(null) }
    var deviceInfoLoading by remember(applicationSession) { mutableStateOf(false) }
    var deviceInfoError by remember(applicationSession) { mutableStateOf<String?>(null) }
    var deviceInfoJob by remember(applicationSession) { mutableStateOf<Job?>(null) }
    var systemObservation by remember(applicationSession) { mutableStateOf(SystemObservationState()) }
    var systemObservationJob by remember(applicationSession) { mutableStateOf<Job?>(null) }
    fun clearObservationForSession() {
        systemObservationJob?.cancel()
        systemObservationJob = null
        systemObservation = SystemObservationState()
    }
    val clearSystemObservation by rememberUpdatedState { clearObservationForSession() }
    val systemActions = remember(scope) {
        SystemActionController(scope, HarmonyTransport::systemActionTarget, beforeSubmit = { clearSystemObservation() })
    }
    val systemActionState by systemActions.state.collectAsState()
    DisposableEffect(systemActions, applicationSession) {
        onDispose { systemActions.clear() }
    }
    var appsError by remember(applicationSession) { mutableStateOf<String?>(null) }

    fun openDocumentation() {
        dispatch("", "open-documentation", ProjectLinks.DOCUMENTATION)
    }

    fun back(): Boolean {
        if (showIncomingShare) {
            showIncomingShare = false
            return true
        }
        if (showTvText) {
            showTvText = false
            return true
        }
        if (mirrorFullscreen) {
            if (managementBackStack.dismissTop()) return true
            mirrorFullscreen = false
            return true
        }
        if (navigation.page == RemotePage.SCREENSHOT && previewFullscreen) {
            previewFullscreen = false
            return true
        }
        if (navigation.page == RemotePage.FILES) {
            if (textFileState.open) {
                textBackRequest++
                return true
            }
            if (managementBackStack.dismissTop()) return true
            fileSelectionBack.value?.let { cancel ->
                cancel()
                return true
            }
        } else if (managementBackStack.dismissTop()) return true
        if (showLayoutEditor) {
            layoutBackRequest++
            return true
        }
        if (showQuickRoutines) {
            routineBackRequest++
            return true
        }
        if (showQuickApps) {
            showQuickApps = false
            return true
        }
        if (navigation.page == RemotePage.REMOTE) return false
        navigation.back()
        return true
    }
    fun feedback(message: String, failed: Boolean = false) {
        result = message
        taskFeedback = taskFeedback.updated(if (failed) FeedbackPhase.ERROR else FeedbackPhase.COMPLETE, message)
    }
    val reportKeyError by rememberUpdatedState<(String) -> Unit>({ feedback(it, failed = true) })
    val remoteKeys = remember(scope) {
        RemoteKeySessionController(scope, HarmonyTransport::toolWriter, HarmonyRemoteKeyLock) { reportKeyError(it) }
    }
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    val voice = HarmonyVoice.controller
    val voiceReceiver by HarmonyVoice.receiver.collectAsState()
    var voiceTargetSdk by remember(applicationSession) { mutableStateOf<Int?>(null) }
    var voiceTargetChecked by remember(applicationSession) { mutableStateOf(false) }
    LaunchedEffect(applicationSession) {
        if (applicationSession != null) {
            voiceTargetSdk = try {
                val response = HarmonyTransport.toolWriter()("device.info", buildJsonObject {})
                Json { ignoreUnknownKeys = true }.decodeFromString<DeviceInfo>(response).sdk
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            voiceTargetChecked = true
        }
    }
    DisposableEffect(page, applicationSession, pageActive) {
        onDispose { voice.cancel() }
    }
    LaunchedEffect(windowFocused) {
        if (!windowFocused) voice.cancel(includePermission = false)
    }
    fun startVoice(): Long? {
        if (!pageActive || !windowFocused || page != RemotePage.REMOTE) return null
        val session = applicationSession ?: return null
        if ((voiceTargetSdk ?: 0) < 34) {
            voice.hint(when {
                !voiceTargetChecked -> VoiceFailure.TARGET_CHECKING
                voiceTargetSdk == null -> VoiceFailure.TARGET_UNKNOWN
                else -> VoiceFailure.TARGET_VERSION
            })
            return null
        }
        val host = HarmonyTransport.connectedHost() ?: return null
        val port = HarmonyTransport.connectedPort() ?: return null
        return voice.start(VoiceDestination(session, "$host:$port", voiceReceiver))
    }
    DisposableEffect(remoteKeys, page, pageActive, windowFocused, applicationSession) {
        onDispose { remoteKeys.cancelAll() }
    }
    val volumeKeysActive = volumeKeys && historyLoaded && connected && pageActive && windowFocused &&
        (page in remoteTypePages || page == RemotePage.SCREENSHOT)
    fun key(key: String) {
        scope.launch {
            try {
                val reply = HarmonyTransport.request("tool", "remote.key", buildJsonObject { put("key", key) })
                if (reply.ok) println("AIRC remote key acknowledged: $key")
                else feedback(reply.error ?: "按键执行失败")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                feedback(error.message ?: "按键执行失败")
            }
        }
    }
    val sendVolumeTap by rememberUpdatedState<(String) -> Unit>(::key)
    DisposableEffect(remoteKeys, volumeKeysActive, page, applicationSession) {
        if (!volumeKeysActive) return@DisposableEffect onDispose {}
        val presses = mutableMapOf<String, String>()
        onHarmonyVolumeKey = { key, action ->
            when (action) {
                "tap" -> sendVolumeTap(key)
                "down" -> if (key !in presses) remoteKeys.down(key)?.let { presses[key] = it } else Unit
                "up", "cancel" -> presses.remove(key)?.let { remoteKeys.up(it, action == "cancel") }
            }
        }
        dispatch("", "volume-keys-listen", "true")
        onDispose {
            onHarmonyVolumeKey = null
            dispatch("", "volume-keys-listen", "false")
            presses.values.forEach { remoteKeys.up(it, cancelled = true) }
        }
    }
    fun sendGesture(tool: String, arguments: JsonObject): Boolean {
        if (touchBusy || status?.tools?.contains(tool) != true) return false
        touchBusy = true
        touchOutput = ""
        scope.launch {
            try {
                val response = HarmonyTransport.request("tool", tool, arguments)
                touchOutput = if (response.ok) response.result ?: "操作完成" else response.error ?: "手势执行失败"
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                touchOutput = "手势发送失败"
            } finally {
                touchBusy = false
            }
        }
        return true
    }

    fun openApplication(packageName: String) {
        if (!connected || "apps.open" !in applicationTools) return
        scope.launch {
            try {
                val target = HarmonyTransport.fileBrowserTarget()
                target.request("apps.open", buildJsonObject { put("package", packageName) })
                target.checkCurrent()
                appDeviceId?.let { updateHarmonyAppShortcuts(it) { saved -> saved.launched(packageName) } }
                feedback("已启动 $packageName")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                feedback(error.message ?: "应用启动失败")
            }
        }
    }

    fun loadAppsWithSizes(includeSizes: Boolean) {
        if (!connected || loading || (includeSizes && sizing) || "apps.list" !in applicationTools) return
        val target = runCatching { HarmonyTransport.fileBrowserTarget() }.getOrNull() ?: return
        appsJob?.cancel()
        loading = true
        sizing = false
        appsError = null
        appsJob = scope.launch {
            try {
                val output = target.request("apps.list", buildJsonObject {
                    if (includeSizes) put("includeSizes", true)
                })
                target.checkCurrent()
                apps = decodeInstalledApps(output)
                loading = false
                sizing = includeSizes
                if (includeSizes) {
                    val measured = awaitAppSizes(output, target::request) { partial ->
                        target.checkCurrent()
                        apps = mergeAppSizes(apps, partial, complete = false)
                    }
                    target.checkCurrent()
                    if (measured != null) apps = mergeAppSizes(apps, measured)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (kotlinx.coroutines.currentCoroutineContext()[Job] === appsJob) appsError = error.message ?: "读取应用失败"
            } finally {
                if (kotlinx.coroutines.currentCoroutineContext()[Job] === appsJob) {
                    loading = false
                    sizing = false
                }
            }
        }
    }

    fun loadApps() = loadAppsWithSizes(false)

    val fileInstallCompleted = installationState.noticeId?.takeIf {
        installationState.phase == "completed" && !installationState.busy
    }
    val catalogInstallCompleted = catalogInstallationState.noticeId?.takeIf {
        catalogInstallationState.phase == "completed" && !catalogInstallationState.busy
    }
    LaunchedEffect(applicationSession, fileInstallCompleted, catalogInstallCompleted) {
        if (fileInstallCompleted != null || catalogInstallCompleted != null) {
            snapshotFlow { loading }.first { !it }
            loadApps()
        }
    }


    DisposableEffect(applicationSession) {
        onDispose { appsJob?.cancel() }
    }

    val canReadDeviceInfo = pageActive && connected && !adbBusy && connection == null

    fun loadDeviceInfo() {
        if (!canReadDeviceInfo || deviceInfoLoading) return
        val target = runCatching { HarmonyTransport.fileBrowserTarget() }.getOrNull() ?: return
        deviceInfoLoading = true
        deviceInfoError = null
        deviceInfoJob = scope.launch {
            try {
                val output = target.request("device.info", buildJsonObject {})
                val report = Json { ignoreUnknownKeys = true }.decodeFromString<DeviceInfo>(output)
                target.checkCurrent()
                deviceInfo = report
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                deviceInfoError = "读取设备信息失败"
            } finally {
                deviceInfoLoading = false
            }
        }
    }

    @OptIn(kotlin.time.ExperimentalTime::class)
    fun loadSystemObservation() {
        if (!canReadDeviceInfo || systemObservation.loading) return
        val target = runCatching { HarmonyTransport.fileBrowserTarget() }.getOrNull() ?: return
        systemObservation = SystemObservationState(loading = true)
        systemObservationJob = scope.launch {
            try {
                val payload = target.request("device.system_state", buildJsonObject {})
                val observation = Json { ignoreUnknownKeys = true }.decodeFromString<TargetSystemState>(payload)
                check(validSystemObservation(observation)) { "系统状态报告无效" }
                target.checkCurrent()
                systemObservation = SystemObservationState(
                    observation = observation,
                    receivedAt = kotlin.time.Clock.System.now().toString(),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                systemObservation = SystemObservationState(error = error.message ?: "查询系统状态失败")
            }
        }
    }

    fun submitText(observe: Boolean) {
        val submitted = draft
        if (!connected || submitted.text.isBlank() || sending || status?.modelConfigured != true) return
        val session = HarmonyTransport.sessionKey ?: return
        textSession = session
        sending = true
        taskFeedback = taskFeedback.updated(FeedbackPhase.THINKING, "正在发送")
        val submittedFrom = navigation.page
        var accepted = false
        fun acceptDraft() {
            if (accepted) return
            accepted = true
            if (draft == submitted) {
                draft = draft.edit("")
                if (navigation.page == submittedFrom) {
                    focus.clearFocus()
                    keyboard?.hide()
                }
            }
        }
        scope.launch {
            try {
                check(HarmonyTransport.sessionKey == session) { "设备连接已改变" }
                val reply = HarmonyTransport.request(
                    "text",
                    arguments = buildJsonObject { put("observeScreen", observe) },
                    text = submitted.text.trim(),
                    expectedSession = session,
                ) {
                    if (HarmonyTransport.sessionKey != session) return@request
                    acceptDraft()
                    progressPhase(it.phase)?.let { phase -> taskFeedback = taskFeedback.updated(phase) }
                }
                check(HarmonyTransport.sessionKey == session) { "设备连接已改变" }
                if (reply.ok) acceptDraft()
                feedback(if (reply.ok) reply.result ?: "执行完成" else reply.error ?: "执行失败", failed = !reply.ok)
            } catch (_: TimeoutCancellationException) {
                if (HarmonyTransport.sessionKey == session) feedback("等待任务结果超时", failed = true)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (HarmonyTransport.sessionKey == session) feedback(error.message ?: "发送失败", failed = true)
            } finally {
                stopTextRequest?.cancel()
                stopTextRequest = null
                sending = false
                textSession = null
            }
        }
    }

    fun stopText() {
        val session = textSession ?: return
        fun current() = textSession == session && HarmonyTransport.sessionKey == session
        if (stopTextRequest?.isActive == true) return
        stopTextRequest = scope.launch {
            if (!current()) return@launch
            try {
                val reply = HarmonyTransport.request("cancel_text", expectedSession = session)
                if (!reply.ok && current()) feedback(reply.error ?: "停止失败", failed = true)
            } catch (_: TimeoutCancellationException) {
                if (current()) feedback("等待停止任务确认超时", failed = true)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (current()) feedback(error.message ?: "停止失败", failed = true)
            }
        }
    }

    fun trackConnectionAttempt(
        address: String,
        servicePort: Int,
        method: ConnectionMethod = ConnectionMethod.TCP,
        entry: DeviceListEntry? = null,
        expectedId: String? = null,
    ) {
        val name = entry?.name ?: address.ifBlank { "无线调试设备" }
        pendingDeviceName = name
        pendingDevice = address.takeIf(String::isNotBlank)?.let { host ->
            val id = expectedId ?: entry?.service?.attributes?.get("id")?.takeIf(String::isNotBlank)
                ?: entry?.history?.firstOrNull()?.id ?: "pending:$host:$servicePort"
            RememberedDevice(id, name, method, host = host, adbPort = entry?.adbDevice?.takeUnless { it.wireless }?.port,
                runtimePort = servicePort, lastConnectedAt = 0)
        }
    }

    fun useAdb(
        install: Boolean,
        entry: DeviceListEntry? = null,
        address: String = host.trim(),
        debugPort: Int? = connectionPortNumber(adbPort),
        servicePort: Int? = connectionPortNumber(port),
        onFailure: () -> Unit = {},
    ) {
        if (adbBusy || connection != null) return
        deviceConnectionResult = ""
        if (!isDeviceIpv4OrHostname(address) ||
            debugPort == null || debugPort !in 1..65535 || (install && (servicePort == null || servicePort !in 1..65535))) {
            adbStatus = "请输入电视的 IPv4 地址或主机名及有效端口"
            return
        }
        adbBusy = true
        checkingAdb = !install
        adbStatus = ""
        if (install) {
            HarmonyTransport.cancelReconnect()
            trackConnectionAttempt(address, checkNotNull(servicePort), entry = entry)
        }
        deviceAdbJob = scope.launch {
            try {
                val report: (String) -> Unit = { adbStatus = it }
                adbStatus = if (install) {
                    val installed = HarmonyAdb.install(address, debugPort, checkNotNull(servicePort), report,
                        beforeChange = { deviceConnectionCommitting = true })
                    val device = HarmonyTransport.connect("$address:${installed.port}")
                    HarmonyDeviceHistory.remember(device, address, installed.port, ConnectionMethod.TCP, debugPort)
                    port = installed.port.toString()
                    installed.message
                } else {
                    HarmonyAdb.inspect(address, debugPort, report)
                }
                println("AIRC $adbStatus")
            } catch (_: TimeoutCancellationException) {
                adbStatus = "等待 ADB 操作结果超时，请查询目标状态"
                onFailure()
            } catch (error: CancellationException) {
                adbStatus = "已取消 ADB 操作"
                throw error
            } catch (error: Exception) {
                adbStatus = error.message ?: "ADB 操作失败"
                onFailure()
                println("AIRC ADB operation failed: $adbStatus")
            } finally {
                deviceAdbJob = null
                deviceConnectionCommitting = false
                adbBusy = false
                checkingAdb = false
                pendingDevice = null
                pendingDeviceName = null
            }
        }
    }

    val serviceDevice = savedDevices.firstOrNull { it.id == (status?.deviceId ?: lastServiceDeviceId) }
    var serviceResult by remember(serviceDevice?.id) { mutableStateOf("") }
    var releaseCheck by remember { mutableStateOf<Job?>(null) }
    var releaseCheckResult by remember { mutableStateOf("") }
    var checkedRelease by remember { mutableStateOf<HarmonyVerifiedRelease?>(null) }
    fun checkOnlineRelease() {
        if (releaseCheck != null || serviceOperation != null || savingRootPreference) return
        checkedRelease = null
        releaseCheckResult = ""
        releaseCheck = scope.launch {
            try {
                val release = withTimeoutOrNull(75_000) { checkHarmonyRuntimeRelease() }
                checkedRelease = release
                releaseCheckResult = release?.let { "在线版本 ${it.release.version} · 发布签名已验证" } ?: "在线版本检查超时"
            } catch (cancelled: CancellationException) {
                releaseCheckResult = "已取消在线版本检查"
                throw cancelled
            } catch (error: Exception) {
                releaseCheckResult = error.message ?: "在线版本检查失败"
            } finally {
                releaseCheck = null
            }
        }
    }
    val serviceHost = serviceDevice?.host
    val servicePort = serviceDevice?.runtimePort
    val serviceAdbPort = serviceDevice?.adbPort
    val serviceManageable = serviceDevice?.hasAdbManagementEndpoint == true &&
        servicePort?.let { it in 1..65535 } == true
    LaunchedEffect(status?.deviceId) {
        status?.deviceId?.let { lastServiceDeviceId = it }
    }
    fun manageService(
        action: HarmonyAdb.ServiceAction,
        onlineRelease: HarmonyVerifiedRelease? = null,
        applyingRootPreference: Boolean = false,
    ) {
        val target = serviceDevice ?: return
        if (!serviceManageable || adbBusy || connection != null || releaseCheck != null ||
            (savingRootPreference && !applyingRootPreference)
        ) return
        val address = checkNotNull(serviceHost)
        val runtimePort = checkNotNull(servicePort)
        adbStatus = "正在连接 ${target.visibleName} 的 ADB"
        if (applyingRootPreference) rootPreferenceFeedback = "已保存，正在重启目标服务…"
        serviceResult = ""
        adbBusy = true
        serviceOperation = scope.launch {
            try {
                val effectiveRelease = if (action == HarmonyAdb.ServiceAction.RESTART) {
                    HarmonyTransport.onlineReleaseFor(target.id)
                } else onlineRelease?.release
                var activePort = runtimePort
                val output = HarmonyAdb.manageService(
                    address, serviceAdbPort, runtimePort,
                    target.method != ConnectionMethod.TCP, target.id, action,
                    report = { adbStatus = it },
                    beforeChange = {
                        serviceChanging = true
                        HarmonyTransport.close()
                    },
                    wirelessGuid = target.wirelessGuid,
                    onlineRelease = effectiveRelease,
                    onRunningPort = { activePort = it },
                    requestedRoot = HarmonyAdb.preferRoot.value.takeIf { applyingRootPreference },
                )
                val storageWarning = if (action == HarmonyAdb.ServiceAction.INSTALL) {
                    try {
                        HarmonyTransport.setOnlineRelease(target.id, onlineRelease)
                        ""
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        " · 无法保存发布选择"
                    }
                } else ""
                serviceResult = if (action == HarmonyAdb.ServiceAction.RESTART || action == HarmonyAdb.ServiceAction.INSTALL) {
                    val live = HarmonyTransport.connect("$address:$activePort", target.id)
                    if (activePort != runtimePort) {
                        val known = HarmonyDeviceHistory.state.value.firstOrNull { it.id == target.id } ?: target
                        HarmonyDeviceHistory.remember(live, address, activePort, known.method, known.adbPort, known.wirelessGuid)
                    }
                    val permissionResult = runtimePermissionResult(HarmonyAdb.preferRoot.value.takeIf { applyingRootPreference }, live.uid)
                    if (applyingRootPreference) rootPreferenceFeedback = "已保存 · $permissionResult"
                    "$output · $permissionResult"
                } else output
                serviceResult += storageWarning
                adbStatus = serviceResult
            } catch (_: TimeoutCancellationException) {
                serviceResult = "等待服务操作结果超时，请重新查询状态"
                if (applyingRootPreference) rootPreferenceFeedback = "设置已保存，未能更新目标服务：$serviceResult"
                adbStatus = serviceResult
            } catch (error: CancellationException) {
                serviceResult = "已取消服务操作"
                if (applyingRootPreference) rootPreferenceFeedback = "设置已保存，已取消重启目标服务"
                adbStatus = serviceResult
                throw error
            } catch (error: Exception) {
                serviceResult = error.message ?: "服务操作失败"
                if (applyingRootPreference) rootPreferenceFeedback = "设置已保存，未能更新目标服务：$serviceResult"
                adbStatus = serviceResult
            } finally {
                serviceOperation = null
                serviceChanging = false
                adbBusy = false
            }
        }
    }

    fun pairWireless(servicePort: Int, pairing: WirelessPairingInput? = null) {
        if (adbBusy || connection != null) return
        deviceConnectionResult = ""
        val qr = pairing == null
        HarmonyTransport.cancelReconnect()
        adbBusy = true
        adbStatus = if (qr) "正在生成配对二维码" else "正在配对"
        val address = pairing?.host ?: host.trim()
        trackConnectionAttempt(address, servicePort, if (qr) ConnectionMethod.WIRELESS_QR else ConnectionMethod.WIRELESS_CODE)
        deviceAdbJob = scope.launch {
            try {
                val (target, installed) = HarmonyAdb.pairAndInstall(
                    address, pairing?.pairingPort, pairing?.connectionPort, pairing?.code, servicePort,
                    beforeChange = { deviceConnectionCommitting = true },
                ) {
                    adbStatus = it
                }
                host = target.host
                wirelessPort = target.port.toString()
                val device = HarmonyTransport.connect("${target.host}:${installed.port}")
                HarmonyDeviceHistory.remember(device, target.host, installed.port,
                    if (qr) ConnectionMethod.WIRELESS_QR else ConnectionMethod.WIRELESS_CODE, target.port, target.guid)
                port = installed.port.toString()
                adbStatus = installed.message
            } catch (_: TimeoutCancellationException) {
                adbStatus = "等待无线配对或部署结果超时，请查询目标状态"
            } catch (error: CancellationException) {
                adbStatus = "已取消无线配对"
                throw error
            } catch (error: Exception) {
                adbStatus = error.message ?: "无线 ADB 配对失败"
            } finally {
                deviceAdbJob = null
                deviceConnectionCommitting = false
                pendingDevice = null
                pendingDeviceName = null
                adbBusy = false
            }
        }
    }

    val keyboardVisible = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    val handleSystemBack by rememberUpdatedState<() -> Boolean>({
        if (keyboardVisible) {
            focus.clearFocus()
            keyboard?.hide()
            true
        } else {
            back()
        }
    })
    DisposableEffect(Unit) {
        onHarmonyBack = { handleSystemBack() }
        onDispose {
            onHarmonyBack = null
            HarmonyTransport.close()
        }
    }
    LaunchedEffect(historyLoaded, pageActive) {
        if (historyLoaded && pageActive && !startupConnectionAttempted) {
            startupConnectionAttempted = true
            if (connection == null && !adbBusy) {
                savedDevices.maxByOrNull { it.lastConnectedAt }?.let(HarmonyTransport::restoreLastDevice)
            }
        }
    }
    LaunchedEffect(page, pageActive, gamepadEnabled) {
        if (page != RemotePage.GAMEPAD || !pageActive || !gamepadEnabled) gamepad.stop()
    }
    DisposableEffect(gamepad) { onDispose { gamepad.stop() } }
    LaunchedEffect(applicationSession) {
        gamepad.clear()
        screenshots.clear()
        preview.clear()
        fileDeletion.clear()
        storage.clear()
        fileMedia.clear()
        apkInspection.clear()
        catalogDelivery.clear()
        routineController?.cancel()
        installation.clear()
        downloads.clear()
        batchDownloads.connectionChanged()
        uploads.connectionChanged()
        urlDownloads.clear(keepUnsubmittedDraft = true)
    }
    var floatingFullRemoteVisible by remember { mutableStateOf(false) }
    val remoteControlsVisible = page == RemotePage.REMOTE || floatingFullRemoteVisible
    val observeMedia = (remoteControlsVisible || page == RemotePage.MEDIA_CONTROL) && mediaAvailable && pageActive
    LaunchedEffect(applicationSession, observeMedia) {
        if (observeMedia) mediaController.observe()
    }
    LaunchedEffect(homeControlError) {
        homeControlError?.let {
            feedback(it)
            homeControlError = null
        }
    }
    LaunchedEffect(remoteControlsVisible, pageActive) { screenPower.setForeground(remoteControlsVisible && pageActive) }

    val mirror by HarmonyMirror.state.collectAsState()
    var mirrorAutoAttempted by remember(page, applicationSession, backgroundGeneration) { mutableStateOf(false) }
    val tvInputDevice = savedDevices.firstOrNull { it.id == status?.deviceId }
    val tvInputWireless = tvInputDevice?.method?.let { it != ConnectionMethod.TCP } == true
    val tvInputPort = if (tvInputWireless) tvInputDevice?.adbPort else tvInputDevice?.adbPort ?: connectionPortNumber(adbPort)
    val tvInputGuid = tvInputDevice?.wirelessGuid
    val watchTvFocus = connected && pageActive && windowFocused && !showTvText && !adbBusy &&
        (page in remoteTypePages || page == RemotePage.SCREENSHOT) &&
        (tvInputDevice?.adbPort != null || !tvInputGuid.isNullOrBlank())
    var tvEditorReady by remember(applicationSession, page, watchTvFocus) { mutableStateOf(false) }
    LaunchedEffect(watchTvFocus, applicationSession, page, tvInputPort, tvInputWireless, tvInputGuid) {
        if (!watchTvFocus) return@LaunchedEffect
        val target = runCatching { HarmonyTransport.fileBrowserTarget() }.getOrNull() ?: return@LaunchedEffect
        val host = HarmonyTransport.connectedHost() ?: return@LaunchedEffect
        while (true) {
            val checked = try {
                withTimeoutOrNull(4_000) {
                    HarmonyAdb.withTvIme(host, tvInputPort, tvInputWireless, tvInputGuid,
                        target::checkCurrent, reportConnection = false) { it.status() }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            tvEditorReady = checked?.let { it.aligned && it.selected && it.ready } == true
            delay(if (checked?.aligned == true && checked.selected) 1_500 else 12_000)
        }
    }
    val showTvFocusPrompt = tvEditorReady && !showIncomingShare && !showQuickApps && !showQuickRoutines &&
        !showLayoutEditor && !quickMenuOpen
    fun openFocusedTvInput() {
        if (applicationSession != HarmonyTransport.sessionKey) return
        requestTvEditorFocus = true
        showTvText = true
    }
    val mirrorRemoteOffset = rememberMirrorRemoteOffset()
    LaunchedEffect(mirror.id, mirrorFullscreen) {
        mirror.id?.let { dispatch(it, "mirror-fullscreen", mirrorFullscreen.toString()) }
        if (mirror.id == null) mirrorFullscreen = false
    }
    if (page == RemotePage.SCREENSHOT) {
        DisposableEffect(applicationSession, pageActive) {
            onDispose { if (pageActive) HarmonyMirror.stop() }
        }
        LaunchedEffect(mirror.id, mirror.hasFrame, mirror.closing) {
            if (mirror.id != null && !mirror.hasFrame && !mirror.closing) {
                delay(90_000)
                HarmonyMirror.stop("等待电视镜像画面超时")
            }
        }
    }
    val mirrorRemoteCompact = rememberSaveable { mutableStateOf(true) }
    val homeRemote: @Composable (Boolean) -> Unit = { floating ->
        if (floating) {
            DisposableEffect(Unit) {
                floatingFullRemoteVisible = true
                onDispose { floatingFullRemoteVisible = false }
            }
        }
        RemoteControls(
            connected && (!floating || (pageActive && "remote.key" in applicationTools)),
            status?.modelConfigured == true, sending, draft.text, ::editCommandDraft, taskFeedback,
            ::key, {
                if (floating) HarmonyMirror.stop()
                navigation.navigate(RemotePage.RESULTS)
            },
            { submitText(observe = false) },
            homeVolume, volumeSetting, remoteVolume::setFraction,
            screenOn, screenBusy, screenPower::toggle,
            homeLayout, ::openApplication,
            volumeKeysAvailable = pageActive && "remote.key" in applicationTools,
            volumeSliderAvailable = pageActive && "media.volume" in applicationTools,
            floating = floating,
            voice = voice.takeUnless { floating },
            beginVoice = ::startVoice,
            connectionProgress = notice?.takeIf { !connected && reconnecting },
            playback = remotePlaybackLabel(connected, mediaAvailable, mediaState),
        )
    }
    val mirrorRemoteContent = rememberSaveableStateHolder()
    val floatingHome: @Composable () -> Unit = {
        mirrorRemoteContent.SaveableStateProvider("floating-full") { homeRemote(true) }
    }
    val appInstallBusy = installationState.busy || catalogInstallationState.busy || catalogDeliveryState.busy
    val appManagementBusy = appCacheState.busy || appControlState.busy || appManagementState.busy
    val appConnectionAvailable = connected && pageActive && !sending && !adbBusy && connection == null
    val canStartFileInstall = installAvailable && appConnectionAvailable && !appManagementBusy &&
        !catalogInstallationState.busy && !catalogDeliveryState.busy
    val fileTaskActive = deletionState.running || urlState.busy || downloadState.running || storageState.busy ||
        fileMediaState.busy || apkState.busy || installationState.busy || batchDownloadState.running || uploadState.running
    val uploadBlocked = uploadSubmissionBlocked(uploadState, batchDownloadState) || uploadState.phase == "paused" ||
        downloadState.running || downloadState.readyToSave || deletionState.running || deletionState.proposal != null
    val mirrorTvInputEnabled = pageActive && connected && ("remote.text" in applicationTools || !adbBusy)
    HarmonyRemoteTheme(theme.isDark(androidx.compose.foundation.isSystemInDarkTheme()), haptics, managementBackStack) {
        if (showIncomingShare) incomingShare?.let { share ->
            val target = savedDevices.firstOrNull { it.id == status?.deviceId }?.visibleName ?: status?.name
            val url = share.text?.trim()?.takeIf { parseHarmonyDownloadAddress(it) != null }
            IncomingShareDialog(
                targetName = target,
                text = share.text,
                error = share.error,
                onClose = { showIncomingShare = false },
                onDevices = {
                    showIncomingShare = false
                    navigation.navigate(RemotePage.DEVICES)
                },
                onRemove = {
                    share.fileToken?.let { dispatch("", "share-file-remove", it) }
                    harmonyIncomingShare.value = null
                },
                onDownload = url?.let { address -> {
                    urlDownloads.editUrl(address)
                    requestedTaskForm = "url"
                    showIncomingShare = false
                    navigation.navigate(RemotePage.FILES)
                } },
                downloadEnabled = !fileTaskActive && !selectingUpload && !textFileState.open,
                onInput = {
                    share.text?.let(tvText::edit)
                    showIncomingShare = false
                    showTvText = true
                },
                inputEnabled = !tvTextState.busy,
            ) {
                share.fileToken?.let { token ->
                    share.fileName?.let { Text(it.take(255), color = RemoteColors.Secondary) }
                    ActionButton("准备上传文件", !fileTaskActive && !uploadBlocked &&
                        !selectingUpload && !textFileState.open) {
                        shareFileError = null
                        uploads.prepareShared(token, ready = {
                            if (showIncomingShare && harmonyIncomingShare.value === share && !textFileState.open) {
                                requestedTaskForm = "upload"
                                showIncomingShare = false
                                navigation.navigate(RemotePage.FILES)
                            }
                        }, failed = { shareFileError = it })
                    }
                }
                shareFileError?.let { ManagementMessage(it, error = true) }
            }
        }
        if (showTvText && phonePasteId == null) {
            val available = connected && "remote.text" in applicationTools
            val imeAvailable = connected && !adbBusy
            val device = savedDevices.firstOrNull { it.id == status?.deviceId }
            val wireless = device?.method?.let { it != ConnectionMethod.TCP } == true
            val debugPort = if (wireless) device?.adbPort else device?.adbPort ?: adbPort.trim().toIntOrNull()
            fun withCurrentTvTarget(action: () -> Unit) {
                if (applicationSession == HarmonyTransport.sessionKey) action()
            }
            fun ime(action: HarmonyTvText.ImeAction) = withCurrentTvTarget {
                tvText.useIme(debugPort, wireless, device?.wirelessGuid, action)
            }
            ManagementDialog("电视输入", "tv-input-dialog", { showTvText = false }, grouped = true) {
                TvInputTarget(device?.visibleName ?: status?.name ?: "尚未选择电视", connected)
                TvInputMethodPanel(
                    useIme = tvTextState.useIme,
                    fallbackTitle = "ASCII 文字",
                    fallbackDescription = "通过遥控服务发送英文字母、数字和 ASCII 符号",
                    onUseIme = { useIme -> withCurrentTvTarget { tvText.selectIme(useIme) } },
                    busy = tvTextState.busy, connected = connected, imeAvailable = imeAvailable, status = tvTextState.ime,
                    enable = { ime(HarmonyTvText.ImeAction.ENABLE) },
                    refresh = { ime(HarmonyTvText.ImeAction.STATUS) },
                    restore = { ime(HarmonyTvText.ImeAction.RESTORE) },
                )
                TvTextDraftPanel(
                    tvTextState.draft, if (tvTextState.useIme) imeAvailable else available,
                    tvTextState.busy, tvText::edit,
                    {
                        if (tvTextState.useIme) ime(HarmonyTvText.ImeAction.COMMIT)
                        else withCurrentTvTarget { tvText.send(available) }
                    }, tvText::cancel,
                    feedback = tvTextState.message ?: "发送只提交文字，使用回车可在电视上确认。",
                    error = tvTextState.error, invalid = tvTextState.invalid,
                    modeReady = !tvTextState.useIme || tvTextState.ime?.let { it.aligned && it.selected } == true,
                    requestEditorFocus = requestTvEditorFocus,
                    onPaste = {
                        val id = HarmonyTransport.nextId()
                        phonePasteId = id
                        phonePasteSession = applicationSession
                        if (!dispatch(id, "tv-input-paste-open", "")) {
                            phonePasteId = null
                            phonePasteSession = null
                            tvText.pasteError("无法打开系统粘贴窗口")
                        }
                    },
                )
                TvTextEditingKeys(connected && "remote.key" in applicationTools && !tvTextState.busy) { code ->
                    withCurrentTvTarget { key(code) }
                }
                TvInputFocusHelp()
            }
        }
        if (mirrorFullscreen && mirror.id != null && mirror.session == applicationSession && (!mirror.closing || mirror.restarting)) {
            HarmonyNativeMirrorOverlay(
                mirror, pageActive && connected && "remote.key" in applicationTools,
                remoteKeys, ::key, mirrorRemoteOffset, mirrorRemoteCompact, floatingHome,
                onExit = { mirrorFullscreen = false },
                onTvInput = { showTvText = true },
                tvInputEnabled = mirrorTvInputEnabled,
                videoTouchEnabled = pageActive && connected && !showTvText,
                showTvFocusPrompt = showTvFocusPrompt,
                openFocusedTvInput = ::openFocusedTvInput,
            )
            return@HarmonyRemoteTheme
        }
        if (showLayoutEditor) {
            RemoteLayoutEditorPanel(
                appDeviceId, status?.name, homeLayout, apps, connected, loading, appsError, ::loadApps,
                saveLayout = { layout -> appDeviceId?.let { saveHarmonyRemoteLayout(it, layout) } },
                close = { showLayoutEditor = false }, backRequest = layoutBackRequest,
            )
        }
        if (showQuickRoutines) routineController?.let { controller ->
            val run by controller.state.collectAsState()
            val history by controller.history.collectAsState()
            val device = appDeviceId
            val routines = device?.let(routineDefinitions::get).orEmpty()
            QuickRoutineLibrary(
                device, status?.name, connected, routines, apps, shortcuts.favorites, loading, appsError,
                run, history, ::loadApps,
                saveRoutine = { if (device != null) quickRoutines.save(device, it) },
                removeRoutine = { if (device != null) quickRoutines.remove(device, it) },
                start = { controller.start(it, connected, device, status?.name) },
                pause = controller::pause, resume = controller::resume, cancel = controller::cancel,
                newId = ::newHarmonyRoutineId, executionTime = ::formatHarmonyRoutineTime,
                onClose = { showQuickRoutines = false }, appIcon = appIcon, backRequest = routineBackRequest,
            )
        }
        if (showQuickApps) {
            val changeShortcuts = appDeviceId?.let { deviceId ->
                { change: (AppShortcuts) -> AppShortcuts -> updateHarmonyAppShortcuts(deviceId, change) }
            }
            LibraryDialog("常用应用", "quick-apps-dialog", { showQuickApps = false }, subtitle = status?.name) {
                ApplicationLibraryPanel(
                    apps, shortcuts.favorites, connected, loading, appsError, ::loadApps,
                    onSelect = { openApplication(it.packageName) },
                    icon = appIcon,
                    onFavorite = changeShortcuts?.let { change -> { name -> change { it.toggle(name) } } },
                    recent = shortcuts.recent,
                    onClearRecent = changeShortcuts?.let { change -> { change { it.copy(recent = emptyList()) } } },
                    onMove = changeShortcuts?.let { change -> { name, direction -> change { it.move(name, direction) } } },
                    selectionAvailable = connected && "apps.open" in applicationTools,
                )
            }
        }
        Scaffold(
            containerColor = RemoteColors.Background,
            topBar = {
                if (page != RemotePage.SCREENSHOT || !previewFullscreen) {
                    val badgeDeviceId = if (connected) status?.deviceId else reconnectTarget?.deviceId
                    val badgeDeviceName = pendingDeviceName
                        ?: savedDevices.firstOrNull { it.id == badgeDeviceId }?.visibleName
                        ?: (if (connected) status?.name else reconnectTarget?.name).orEmpty()
                    MobileRemoteTopBar(
                        page = page,
                        onNavigateTo = navigation::navigate,
                        onBack = { back() },
                        connection = { compact ->
                            RemoteConnectionBadge(
                                connected && pendingDeviceName == null, pendingDeviceName != null || reconnecting,
                                badgeDeviceName, pageActive, compact = compact,
                            ) { navigation.navigate(RemotePage.DEVICES) }
                        },
                        title = when {
                            page == RemotePage.REMOTE -> "AIRC"
                            page == RemotePage.FILES && textFileState.open -> FILE_TEXT_EDITOR_TITLE
                            else -> page.title
                        },
                        contentModifier = Modifier.windowInsetsPadding(TopAppBarDefaults.windowInsets),
                        menuLabel = "菜单",
                        openShare = incomingShare?.let { { showIncomingShare = true } },
                        gamepadActions = {
                            GamepadSessionButton(
                                gamepadState, gamepadEnabled && pageActive,
                                { gamepad.start(gamepadEnabled && pageActive, allowSynthetic = true) }, { gamepad.stop() },
                            )
                            GamepadTypeSelector(gamepadState, gamepad::selectType)
                        },
                        homeActions = {
                            RemoteQuickMenu(
                                quickMenuOpen, { quickMenuOpen = it },
                                onApps = {
                                    showQuickApps = true
                                    if (apps.isEmpty()) loadApps()
                                },
                                onInput = { showTvText = true },
                                onRoutines = routineController?.let { { showQuickRoutines = true } },
                                onEditLayout = { showLayoutEditor = true },
                                label = "遥控器更多功能",
                            )
                        },
                    )
                }
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
                when (page) {
                    RemotePage.REMOTE -> CompositionLocalProvider(LocalRemoteKeySender provides remoteKeys) {
                        homeRemote(false)
                    }
                    RemotePage.REMOTE_TYPES -> pageState.SaveableStateProvider(page.name) {
                        RemoteTypePicker(navigation.selectedRemoteType, navigation::navigate)
                    }
                    RemotePage.TEXT -> pageState.SaveableStateProvider(page.name) {
                        TextCommandsPage(
                            draft.text, ::editCommandDraft, connected, status?.modelConfigured == true, sending,
                            result, taskFeedback.commandSummary(sending), taskFeedback.phase == FeedbackPhase.ERROR,
                            onSubmit = ::submitText, onStop = ::stopText,
                            modifier = Modifier.imePadding(),
                        )
                    }
                    RemotePage.MENU -> RemoteFeatureMenu(navigation::navigate)
                    RemotePage.DEVICES -> pageState.SaveableStateProvider(page.name) {
                        DevicesPage(Modifier.imePadding()) {
                            val qrPng by HarmonyAdb.pairingQr.collectAsState()
                            val qr = rememberScreenshotImage(qrPng) { Image.makeFromEncoded(it).toComposeImageBitmap() }
                            qr?.getOrNull()?.let { image ->
                                WirelessPairingQrDialog(image) { deviceAdbJob?.cancel() }
                            }
                            LaunchedEffect(qr) {
                                if (qr?.isFailure == true) deviceAdbJob?.cancel()
                            }
                            val pairingCodeState = remember { mutableStateOf("") }
                            var pairingCode by pairingCodeState
                            val diagnostics by HarmonyNetworkDiagnostics.state.collectAsState()
                            var revealConnection by remember { mutableIntStateOf(0) }
                            DisposableEffect(pageActive, backgroundGeneration) {
                                onDispose { HarmonyNetworkDiagnostics.cancel() }
                            }
                            val adbConnected by HarmonyAdb.isConnected.collectAsState()
                            val cancellable = !deviceConnectionCommitting &&
                                (deviceSwitch != null || deviceAdbJob?.isActive == true ||
                                    ((connection != null || reconnecting) && !adbBusy))
                            val connectionStatus = when {
                                adbBusy -> adbStatus
                                connection != null -> deviceConnectionResult.ifBlank { "正在连接 ${pendingDeviceName.orEmpty()}" }
                                reconnecting -> notice.orEmpty()
                                deviceConnectionResult.isNotBlank() -> deviceConnectionResult
                                adbStatus.isNotBlank() -> adbStatus
                                !notice.isNullOrBlank() -> notice.orEmpty()
                                else -> savedDevices.firstOrNull { it.id == status?.deviceId }?.visibleName ?: status?.name.orEmpty()
                            }
                            ConnectionStatusSummary(
                                connected = connected,
                                connecting = pendingDeviceName != null,
                                reconnecting = reconnecting,
                                adbConnected = adbConnected, cancellable = cancellable,
                                cancel = cancelConnection@{
                                    if (deviceConnectionCommitting) return@cancelConnection
                                    deviceSwitch?.cancel()
                                    val adbOperation = deviceAdbJob
                                    if (adbOperation?.isActive == true) {
                                        adbOperation.cancel()
                                    } else {
                                        connection?.cancel()
                                        HarmonyTransport.cancelReconnect()
                                        deviceConnectionResult = "已取消连接"
                                    }
                                },
                                status = connectionStatus,
                                checkingAdb = checkingAdb,
                                disconnect = if (!cancellable && !adbBusy) {
                                    {
                                        HarmonyTransport.close()
                                        deviceConnectionResult = ""
                                        adbStatus = ""
                                    }
                                } else null,
                            )
                            fun connectDevice(
                                address: String, number: Int, expectedId: String? = null, discoveredAdbPort: Int? = null,
                                entry: DeviceListEntry? = null,
                            ) {
                                if (connection != null || adbBusy) return
                                adbStatus = ""
                                if (!isDeviceIpv4OrHostname(address)) {
                                    deviceConnectionResult = "请输入有效的局域网地址"
                                    return
                                }
                                val saved = savedDevices.firstOrNull { it.id == expectedId }
                                val savedWireless = saved?.takeIf { it.method != ConnectionMethod.TCP }
                                val savedDebugPort = saved?.adbPort?.takeIf { address == saved.host && it in 1..65535 }
                                val discoveredTcpPort = discoveredAdbPort?.takeIf { it in 1..65535 }
                                val recoveryTcpPorts = if (entry != null && expectedId != null) {
                                    tcpAdbRecoveryPorts(discoveredTcpPort, savedDebugPort)
                                } else {
                                    listOfNotNull(discoveredTcpPort, savedDebugPort).distinct()
                                }
                                val recoveryPort = if (savedWireless != null) {
                                    savedWireless.wirelessGuid?.let { discoveredDevices.wirelessPort(address, it) }
                                        ?: savedDebugPort
                                } else {
                                    recoveryTcpPorts.firstOrNull()
                                }
                                deviceConnectionResult = ""
                                trackConnectionAttempt(address, number, entry = entry, expectedId = expectedId)
                                connection = scope.launch {
                                    var recovering = false
                                    var recoveredPort: Int? = null
                                    var activePort = number
                                    try {
                                        val target = "$address:$number"
                                        val device = try {
                                            HarmonyTransport.connect(target, expectedId)
                                        } catch (error: CancellationException) {
                                            throw error
                                        } catch (error: HarmonyTransport.DeviceChanged) {
                                            throw error
                                        } catch (error: Exception) {
                                            if (expectedId == null || (recoveryPort == null && savedWireless?.wirelessGuid.isNullOrBlank())) throw error
                                            recovering = true
                                            host = address
                                            port = number.toString()
                                            if (savedWireless != null) wirelessPort = recoveryPort?.toString().orEmpty()
                                            else adbPort = recoveryPort.toString()
                                            val needsUpgrade = error is RuntimeAlignmentRequired
                                            deviceConnectionResult = if (needsUpgrade) "服务与当前 App 不匹配，正在通过 ADB 部署配套版本…"
                                                else "遥控服务不可用，正在通过 ADB 恢复…"
                                            val installed = HarmonyAdb.install(address, recoveryPort, number, { deviceConnectionResult = it },
                                                wireless = savedWireless != null, expectedDeviceId = expectedId, restart = needsUpgrade,
                                                wirelessGuid = savedWireless?.wirelessGuid, onConnectedPort = { recoveredPort = it },
                                                beforeChange = { deviceConnectionCommitting = true },
                                                fallbackTcpPorts = if (savedWireless == null) recoveryTcpPorts.drop(1) else emptyList(),
                                                onlineRelease = HarmonyTransport.onlineReleaseFor(expectedId))
                                            activePort = installed.port
                                            HarmonyTransport.connect("$address:$activePort", expectedId)
                                        }
                                        val known = savedDevices.firstOrNull { it.id == device.deviceId }
                                        val knownWireless = known?.takeIf { it.method != ConnectionMethod.TCP }
                                        val debugPort = if (knownWireless != null) {
                                            recoveredPort ?: knownWireless.wirelessGuid?.let { discoveredDevices.wirelessPort(address, it) }
                                                ?: knownWireless.adbPort?.takeIf { address == knownWireless.host }
                                        } else {
                                            recoveredPort ?: discoveredTcpPort
                                                ?: known?.adbPort?.takeIf { address == known.host && it in 1..65535 }
                                                ?: 5555.takeIf { entry != null }
                                                ?: connectionPortNumber(adbPort)
                                        }
                                        HarmonyDeviceHistory.remember(device, address, activePort, known?.method ?: ConnectionMethod.TCP,
                                            debugPort, known?.wirelessGuid)
                                        host = address
                                        port = activePort.toString()
                                        debugPort?.let {
                                            if (knownWireless != null) wirelessPort = it.toString() else adbPort = it.toString()
                                        }
                                        deviceConnectionResult = "已连接 ${device.name ?: address}"
                                        if (navigation.page == RemotePage.DEVICES) back()
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (error: Exception) {
                                        deviceConnectionResult = error.message ?: "连接失败"
                                        val needsManualDeployment = error is RuntimeAlignmentRequired && !recovering
                                        if (recovering || needsManualDeployment) {
                                            if (savedWireless == null) {
                                                connectionDraft.prefillTcp(address, recoveredPort ?: recoveryPort, activePort)
                                                pairingCode = ""
                                            } else {
                                                host = address
                                                port = activePort.toString()
                                                connectionExpanded = true
                                                connectionMethod = ConnectionMethod.WIRELESS_CODE
                                                recoveredPort?.let { wirelessPort = it.toString() }
                                            }
                                            if (needsManualDeployment) {
                                                if (savedWireless != null) {
                                                    wirelessPort = recoveryPort?.toString().orEmpty()
                                                    pairingPort = ""
                                                    pairingCode = ""
                                                }
                                                deviceConnectionResult += "。请核对 ADB 端口后安装配套服务，或重新进行无线配对。"
                                            }
                                            revealConnection++
                                        }
                                    } finally {
                                        deviceConnectionCommitting = false
                                        connection = null
                                        pendingDevice = null
                                        pendingDeviceName = null
                                    }
                                }
                            }
                            val reconnectingDevice = savedDevices.firstOrNull { it.id == reconnectTarget?.deviceId }
                            val connectingDevice = pendingDevice ?: reconnectingDevice.takeIf { pendingDeviceName == null }
                            val entries = mergeDeviceList(
                                savedDevices, discoveredDevices.services, discoveredDevices.adb, status?.deviceId, connectingDevice,
                            )
                            val deviceBusy = connection != null || adbBusy || deviceSwitch != null
                            val canChooseDevice = deviceSwitch == null && !deviceConnectionCommitting &&
                                (!adbBusy || deviceAdbJob?.isActive == true)
                            fun chooseDevice(select: () -> Unit) {
                                if (deviceSwitch != null || deviceConnectionCommitting) return
                                val previous = connection ?: deviceAdbJob
                                if (previous == null) {
                                    if (!adbBusy) select()
                                    return
                                }
                                val switch = scope.launch(start = CoroutineStart.LAZY) {
                                    try {
                                        previous.cancelAndJoin()
                                        if (navigation.page == RemotePage.DEVICES) select()
                                    } finally {
                                        deviceSwitch = null
                                    }
                                }
                                deviceSwitch = switch
                                switch.start()
                            }
                            NearbyDevicesSection(
                                entries,
                                discoveredDevices.scanning,
                                discoveredDevices.scanStatus,
                                refresh = ::refreshDevices,
                                scanDetails = discoveredDevices.scanDetails,
                                discoveryError = listOfNotNull(discoveredDevices.error, discoveredDevices.tcpAdbError, discoveredDevices.wirelessError)
                                    .joinToString(" · ").ifBlank { null },
                            ) { entry ->
                                val saved = entry.history.firstOrNull()
                                val service = entry.service
                                fun openWirelessPairing() {
                                    if (!connectionDraft.prefillWirelessPairing(entry)) return
                                    HarmonyTransport.cancelReconnect()
                                    pairingCode = ""
                                    revealConnection++
                                }
                                fun connectEntry() {
                                    val address = service?.host ?: saved?.host
                                    val number = service?.port ?: saved?.runtimePort ?: 9876.takeIf { saved != null }
                                    if (address != null && number != null) {
                                        connectDevice(address, number, entry.expectedRuntimeDeviceId,
                                            entry.adbDevice?.takeIf { !it.wireless && it.host == address }?.port, entry)
                                    } else {
                                        entry.adbDevice?.let { device ->
                                            host = device.host
                                            if (device.wireless) {
                                                openWirelessPairing()
                                            } else {
                                                val servicePort = connectionPortNumber(port) ?: 9876
                                                adbPort = device.port.toString()
                                                port = servicePort.toString()
                                                useAdb(install = true, entry = entry) {
                                                    if (navigation.page == RemotePage.DEVICES) {
                                                        connectionDraft.prefillTcp(device.host, device.port, servicePort)
                                                        pairingCode = ""
                                                        revealConnection++
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                val entryConnected = connected && entry.matchesDeviceId(status?.deviceId)
                                DeviceListRow(
                                    entry,
                                    connected = entryConnected,
                                    connecting = entry.connectingName != null && !entryConnected,
                                    scanning = discoveredDevices.scanning,
                                    managementEnabled = !deviceBusy,
                                    connectEnabled = canChooseDevice,
                                    onRename = HarmonyDeviceHistory::rename,
                                    onForget = HarmonyDeviceHistory::forget,
                                    onWirelessPairing = { chooseDevice(::openWirelessPairing) },
                                    onConnect = { chooseDevice(::connectEntry) },
                                )
                            }
                            ManualDeviceConnectionForm(
                                draft = connectionDraft,
                                pairingCodeState = pairingCodeState,
                                enabled = !deviceBusy,
                                revealRequest = revealConnection,
                                onLan = { address, number -> connectDevice(address, number) },
                                onTcp = { address, debugPort, servicePort ->
                                    useAdb(true, address = address.trim(), debugPort = debugPort, servicePort = servicePort)
                                },
                                onPair = { pairing, servicePort -> pairWireless(servicePort, pairing) },
                                onQr = { servicePort -> pairWireless(servicePort) },
                                onCheckAdb = { address, debugPort -> useAdb(false, address = address, debugPort = debugPort) },
                                inProgress = deviceBusy,
                            )
                            val savedDiagnosticTarget = savedDiagnosticDevice(savedDevices, reconnectTarget?.deviceId)
                            DeviceDiagnosticsPanel(
                                diagnostics, connectionDraft.diagnosticHost, port, HarmonyTransport.connectedHost(),
                                HarmonyTransport.connectedPort(),
                                pageActive && !deviceBusy,
                                HarmonyNetworkDiagnostics::run, HarmonyNetworkDiagnostics::cancel,
                                savedDevice = savedDiagnosticTarget,
                            )
                        }
                    }
                    RemotePage.DEVICE_INFO -> pageState.SaveableStateProvider(page.name) {
                        DisposableEffect(pageActive, applicationSession) {
                            onDispose {
                                if (systemObservation.loading) clearObservationForSession()
                                deviceInfoJob?.cancel()
                                systemActions.cancelPreparation()
                            }
                        }
                        val canRunSystemAction = canReadDeviceInfo && status?.uid == 0
                        val device = savedDevices.firstOrNull { it.id == status?.deviceId }
                        DeviceInformationPage(
                            device = device,
                            connected = connected,
                            version = status?.version,
                            permission = runtimePermissionLabel(status?.uid),
                            connectedName = status?.name,
                            connectedId = status?.deviceId,
                            connectedHost = HarmonyTransport.connectedHost(),
                            connectedPort = HarmonyTransport.connectedPort(),
                            tools = applicationTools,
                            observation = systemObservation,
                            actions = systemActionState,
                            canRefresh = canReadDeviceInfo,
                            canRunSystemAction = canRunSystemAction,
                            systemActionTargetName = device?.visibleName ?: status?.name,
                            hardware = deviceInfo,
                            hardwareLoading = deviceInfoLoading,
                            hardwareError = deviceInfoError,
                            refreshObservation = ::loadSystemObservation,
                            prepareAction = { systemActions.prepare(it, canRunSystemAction) },
                            confirmAction = systemActions::confirm,
                            refreshHardware = ::loadDeviceInfo,
                        )
                    }
                    RemotePage.SERVICE -> pageState.SaveableStateProvider(page.name) {
                        val canManageService = serviceManageable && !adbBusy && connection == null &&
                            releaseCheck == null && !savingRootPreference
                        ServiceManagementPage(
                            status?.version, canManageService, serviceResult,
                            "安装 / 更新服务", deploy = { manageService(HarmonyAdb.ServiceAction.INSTALL) },
                            query = { manageService(HarmonyAdb.ServiceAction.QUERY) },
                            restart = { manageService(HarmonyAdb.ServiceAction.RESTART) },
                            stop = { manageService(HarmonyAdb.ServiceAction.STOP) },
                            progress = if (releaseCheck != null) "正在检查在线版本…" else adbStatus.takeIf { serviceOperation != null },
                            cancel = (releaseCheck ?: serviceOperation?.takeUnless { serviceChanging })
                                ?.let { operation -> { operation.cancel() } },
                            targetName = serviceDevice?.visibleName ?: status?.name ?: HarmonyTransport.connectedHost(),
                            needsAdb = !serviceManageable,
                            openDevices = { navigation.navigate(RemotePage.DEVICES) },
                        ) {
                            OnlineServiceReleaseActions(
                                releaseCheck == null && serviceOperation == null && !savingRootPreference,
                                releaseCheckResult, ::checkOnlineRelease,
                                canManageService,
                                checkedRelease?.let { release -> { manageService(HarmonyAdb.ServiceAction.INSTALL, release) } },
                                onOpenRepository = { dispatch("", "open-release-repository", RuntimeReleaseSource.GITHUB_REPOSITORY) },
                            )
                        }
                    }
                    RemotePage.PERMISSIONS -> pageState.SaveableStateProvider(page.name) {
                        val preferRoot by HarmonyAdb.preferRoot.collectAsState()
                        RuntimePermissionsPage(
                            runtimePermissionLabel(status?.uid),
                            preferRoot = status?.uid?.let { it == 0 } ?: preferRoot ?: false,
                            enabled = !savingRootPreference && !adbBusy && connection == null,
                            output = result,
                            feedback = rootPreferenceFeedback,
                            onChange = { enabled ->
                                if (!savingRootPreference) {
                                    savingRootPreference = true
                                    rootPreferenceFeedback = "正在保存运行权限设置…"
                                    val originalSession = HarmonyTransport.sessionKey
                                    scope.launch {
                                        try {
                                            HarmonyAdb.setRootPreference(enabled)
                                            if (originalSession != null && serviceManageable && !adbBusy && connection == null &&
                                                releaseCheck == null && HarmonyTransport.sessionKey == originalSession
                                            ) {
                                                manageService(HarmonyAdb.ServiceAction.RESTART, applyingRootPreference = true)
                                            } else {
                                                rootPreferenceFeedback = "已保存为首次部署偏好。已部署的设备请连接后在此切换权限。"
                                            }
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (error: Exception) {
                                            rootPreferenceFeedback = error.message ?: "无法保存运行权限设置"
                                        } finally {
                                            savingRootPreference = false
                                        }
                                    }
                                }
                            },
                        )
                    }
                    RemotePage.MODEL -> pageState.SaveableStateProvider(page.name) {
                        val profiles = modelProfiles
                        if (profiles == null) {
                            PageContent { Text("正在读取加密模型配置…") }
                        } else {
                            ModelProfileEditor(
                                profiles, connected, status?.modelConfigured == true,
                                profiles::sync, profiles::clear,
                                targetBusy = sending || adbBusy || connection != null,
                                foreground = pageActive, backgroundGeneration = backgroundGeneration,
                            )
                        }
                    }
                    RemotePage.SCHEDULES -> pageState.SaveableStateProvider(RemotePage.SCHEDULES.name) {
                        SchedulePage(
                            schedules, connected, apps, ::loadApps,
                            target = savedDevices.firstOrNull { it.id == status?.deviceId },
                            connectedName = status?.name,
                            foreground = pageActive,
                            backgroundGeneration = backgroundGeneration,
                        )
                    }
                    RemotePage.MEDIA_CONTROL -> pageState.SaveableStateProvider(RemotePage.MEDIA_CONTROL.name) {
                        MediaControlPage(
                            mediaController, mediaState, connected && pageActive, mediaTools,
                            connectionKey = applicationSession,
                            volumeControls = {
                                CompositionLocalProvider(LocalRemoteKeySender provides remoteKeys) {
                                    PlaybackVolumeControls(
                                        homeVolume, connected && pageActive, volumeSetting,
                                        remoteVolume::setFraction, ::key,
                                        keysAvailable = "remote.key" in mediaTools, sliderAvailable = "media.volume" in mediaTools,
                                    )
                                }
                            },
                        )
                    }
                    RemotePage.FILES -> {
                        DisposableEffect(fileDeletion, installation) {
                            onDispose {
                                fileDeletion.dismissPending()
                                installation.dismissPending()
                                uploads.confirm(false)
                            }
                        }
                        LaunchedEffect(files, fileAvailable, fileState.root) {
                            if (fileAvailable && !fileState.loaded && !fileState.loading && fileState.error == null) files.refresh(true)
                        }
                        if (textFileState.open) {
                            pageState.SaveableStateProvider("text:$applicationSession:${textFileState.root}/${textFileState.path}") {
                                FileTextEditor(
                                    textFileState, textSaveState, fileAvailable, textFiles::edit,
                                    onSave = textFiles::save, onContinue = { textFiles.load(approved = true) },
                                    onRetry = { textFiles.load() }, onClose = textFiles::close,
                                    onCancelSave = textFiles::cancel, onConfirmSave = textFiles::confirm,
                                    showHeader = false, backRequest = textBackRequest,
                                )
                            }
                        } else pageState.SaveableStateProvider("file-browser") {
                            val thumbnails = remember(applicationSession, fileState.root, fileState.path, fileState.contentRevision) {
                                HarmonyFileThumbnails()
                            }
                            val taskFeedbacks = fileTaskFeedbacks(
                                batchDownloadState, uploadState, urlState, storageState, apkState, installationState, fileMediaState,
                                deletionState, downloadState,
                            )
                            val directoryAvailable = fileAvailable && !uploadState.running
                            val deletionAvailable = directoryAvailable && !deletionState.running && !urlState.busy &&
                                "files.delete" in applicationTools
                            FileBrowserPanel(
                                fileState, fileAvailable,
                                onRefresh = { files.refresh(fileAvailable) },
                                onParent = { files.parent(fileAvailable) },
                                onMore = { files.more(fileAvailable) },
                                onEnter = { files.enter(it, fileAvailable) },
                                onInspect = { files.inspect(it, fileAvailable && "files.stat" in applicationTools) },
                                onRoot = files::selectRoot,
                                onNavigate = { files.ancestor(it, fileAvailable) },
                                directoryAvailable = directoryAvailable,
                                onCreateDirectory = if ("files.mkdir" in applicationTools) {
                                    { name -> files.createDirectory(name, directoryAvailable) }
                                } else null,
                                onRename = if ("files.rename" in applicationTools && !uploadBlocked) {
                                    { entry, name -> files.rename(entry, name, fileAvailable) }
                                } else null,
                                selectionDeviceKey = applicationSession,
                                selectionBackHandler = { active, cancel -> BindFileSelectionBack(fileSelectionBack, active, cancel) },
                                onText = if (fileAvailable && filePreviewAvailable) { entry ->
                                    val path = listOf(fileState.path, entry.name).filter(String::isNotEmpty).joinToString("/")
                                    val writable = !fileState.readOnly && !entry.isSymbolicLink &&
                                        fileTransferAvailable && "files.prepare_overwrite" in applicationTools
                                    textFiles.open(fileState.root, path, writable)
                                } else null,
                                previewContent = if (filePreviewAvailable) {
                                    { entry ->
                                        val path = listOf(fileState.path, entry.name).filter { it.isNotEmpty() }.joinToString("/")
                                        val kind = filePreviewKind(entry)
                                        if (kind == FilePreviewKind.AUDIO || kind == FilePreviewKind.VIDEO) {
                                            HarmonyFilePlayer(fileState.root, path, kind == FilePreviewKind.VIDEO, applicationSession)
                                        } else {
                                            HarmonyFilePreview(fileState.root, path, entry, applicationSession)
                                        }
                                    }
                                } else null,
                                onDelete = if (deletionAvailable) {
                                    { entry ->
                                        val path = listOf(fileState.path, entry.name).filter { it.isNotEmpty() }.joinToString("/")
                                        fileDeletion.delete(fileState.root, path, entry.kind == "directory" && !entry.isSymbolicLink) {
                                            files.refresh(fileAvailable)
                                        }
                                    }
                                } else null,
                                thumbnail = { entry, modifier ->
                                    val thumbnailAvailable = if (entry.name.endsWith(".apk", ignoreCase = true)) {
                                        "apps.apk_icon" in applicationTools
                                    } else filePreviewAvailable
                                    HarmonyFileThumbnail(
                                        entry, modifier, thumbnails, fileState.root,
                                        listOf(fileState.path, entry.name).filter { it.isNotEmpty() }.joinToString("/"),
                                        pageActive && fileAvailable && thumbnailAvailable,
                                    )
                                },
                                apkInstallationAvailable = apkAvailable && !apkState.busy && !installationState.busy,
                                onApk = if (apkAvailable) { entry ->
                                    if (!installationState.busy) {
                                        val path = listOf(fileState.path, entry.name).filter { it.isNotEmpty() }.joinToString("/")
                                        apkInspection.inspect(fileState.root, path, !fileState.readOnly && !entry.isSymbolicLink)
                                    }
                                } else null,
                                onMedia = if (fileMediaAvailable) { entry ->
                                    val path = listOf(fileState.path, entry.name).filter { it.isNotEmpty() }.joinToString("/")
                                    fileMedia.inspect(fileState.root, path, true, canPublishMedia && fileState.root != "downloads")
                                } else null,
                                onDownloadSelected = { names, mode ->
                                    if (fileTransferAvailable) batchDownloads.start(fileState.root, fileState.path, names, mode)
                                },
                                batchDownloadEnabled = fileTransferAvailable && !batchDownloadState.running && !batchDownloadState.saving &&
                                    !batchDownloadState.paused && !batchDownloadState.readyToSave,
                                batchFolderExport = folderExport,
                                onDownload = if (fileTransferAvailable && !downloadState.running) {
                                    { entry ->
                                        val path = listOf(fileState.path, entry.name).filter { it.isNotEmpty() }.joinToString("/")
                                        downloads.start(fileState.root, path)
                                    }
                                } else null,
                                operationSection = taskFeedbacks.firstOrNull()?.section ?: "upload",
                                operationActive = fileTaskActive,
                                taskFeedbacks = taskFeedbacks,
                                requestedFileForm = requestedTaskForm ?: "media".takeIf { requestedPlaybackForm },
                                onFileFormOpened = {
                                    if (requestedTaskForm != null) requestedTaskForm = null else requestedPlaybackForm = false
                                },
                                taskGroups = fileTaskGroups(
                                    batchDownloadState, uploadState, urlState, storageState, apkState, installationState, fileMediaState,
                                    deletionState, downloadState,
                                ),
                                taskTools = buildSet {
                                    add("tasks")
                                    add("url")
                                    add("upload")
                                    if (storageSupported) add("storage")
                                    if (apkAvailable) add("apk")
                                },
                                transfer = { section ->
                                    if (section == "upload" || section == "task:upload") {
                                        val canUpload = fileTransferAvailable && !fileState.readOnly
                                        if (section == "upload") {
                                            UploadFilesPanel(
                                                uploadSources.map { it.name }, uploadSources.singleOrNull()?.size,
                                                fileState, canUpload, uploadBlocked || selectingUpload,
                                                select = uploads::select,
                                                upload = { name, overwrite ->
                                                    if (canUpload && !uploadBlocked) uploads.upload(fileState.root, fileState.path, name, overwrite) {
                                                        files.refresh(fileAvailable)
                                                    }
                                                },
                                                uploadMany = {
                                                    if (canUpload && !uploadBlocked) uploads.upload(fileState.root, fileState.path, null) {
                                                        files.refresh(fileAvailable)
                                                    }
                                                },
                                                overwriteAvailable = "files.prepare_overwrite" in applicationTools,
                                                selectionEnabled = !selectingUpload && !uploadState.running,
                                            )
                                        }
                                        FileTransferPanel(
                                            uploadState, fileState.root, fileState.path, canUpload,
                                            onSelect = {}, onUpload = {}, onCancel = uploads::cancelUpload, onSave = {},
                                            onConfirm = uploads::confirm, operation = "upload", tasksOnly = true,
                                            onPause = if (uploads.hasBatch) uploads::pauseBatch else null,
                                            onResume = { uploads.resumeBatch { files.refresh(fileAvailable) } },
                                            resumeAvailable = fileAvailable && uploads.canResumeBatch(status?.deviceId),
                                        )
                                        CompletedUploadPlayerAction(uploadState, fileMediaAvailable, fileMediaState.busy) { root, path ->
                                            fileMedia.inspect(root, path, fileMediaAvailable)
                                            requestedPlaybackForm = true
                                        }
                                    }
                                    if (section == "batch" || section == "task:batch") {
                                        BatchTransferPanel(
                                            batchDownloadState, fileAvailable && status?.deviceId == batchDownloadState.target,
                                            pause = batchDownloads::pause,
                                            resume = batchDownloads::resume,
                                            cancel = batchDownloads::clear,
                                            save = batchDownloads::saveZip,
                                            saveIndividual = if (folderExport) batchDownloads::saveFolder else batchDownloads::saveNext,
                                            resumeDescription = "最多32个文件。重新连接原设备后可继续，已校验的文件会保留，当前文件从最后确认的分块继续。",
                                            folderExport = folderExport,
                                            saveNext = batchDownloads::saveNext,
                                        )
                                    }
                                    if (section == "apk" || section == "task:apk") {
                                        val apk = apkState.info?.takeIf { it.root == fileState.root && !fileState.readOnly }
                                        val canInstall = canStartFileInstall && !apkState.busy && !fileState.readOnly
                                        apk?.let { info ->
                                            HarmonyFileThumbnail(
                                                TargetFileEntry(info.path.substringAfterLast('/'), "file", info.sizeBytes),
                                                Modifier.size(RemoteDimensions.FileGridThumbnail),
                                                thumbnails, info.root, info.path,
                                                pageActive && fileAvailable && "apps.apk_icon" in applicationTools,
                                            )
                                        }
                                        ApkInspectionPanel(apkState, apkInspection::cancel)
                                        if (installAvailable || installationState.noticeId != null) {
                                            AppInstallationPanel(
                                                installationState, apk, canInstall,
                                                onPrepare = { update -> apk?.let { installation.prepare(it, update, canInstall) } },
                                                onConfirm = installation::confirm,
                                                onCancel = installation::cancel,
                                                onAdd = { apk?.let(installation::add) },
                                                onRemove = installation::remove,
                                                onPrepareSet = { update -> installation.prepareSelected(update, canInstall) },
                                                installLabel = "在被控设备安装此 APK",
                                                tasksOnly = section.startsWith("task:"),
                                            )
                                        }
                                    }
                                    if (section == "media" || section == "task:media") {
                                        FileMediaPanel(
                                            fileMediaState, fileMediaAvailable,
                                            onChoose = fileMedia::choose,
                                            onOpen = { fileMedia.open(fileMediaAvailable) },
                                            onRelease = { fileMedia.release(fileMediaAvailable) },
                                            onMode = if (canPublishMedia) { local ->
                                                fileMediaState.players?.let { fileMedia.inspect(it.root, it.path, fileMediaAvailable, local) }
                                            } else null,
                                            onCancel = fileMedia::cancel,
                                            onRecover = if ("media.publications" in applicationTools && "media.release" in applicationTools) {
                                                { fileMedia.recover(fileMediaAvailable) }
                                            } else null,
                                            onReleaseCopy = { fileMedia.releaseCopy(it, fileMediaAvailable) },
                                            tasksOnly = section.startsWith("task:"),
                                        )
                                    }
                                    if (section == "storage" || section == "task:storage") {
                                        val canAnalyze = fileAvailable && storageSupported && !fileState.readOnly
                                        val canDelete = canAnalyze && deletionAvailable && !storageState.busy && !downloadState.running
                                        StorageAnalysisPanel(
                                            storageState, canAnalyze,
                                            { storage.analyze(fileState.root, fileState.path, canAnalyze) },
                                            storage::cancel,
                                            tasksOnly = section.startsWith("task:"),
                                            onDelete = if ("files.delete" in applicationTools) { file ->
                                                val report = storageState.report
                                                if (canDelete && report != null) {
                                                    fileDeletion.delete(report.root, file.path, recursive = false) {
                                                        val result = fileDeletion.state.value
                                                        if (result.phase == "completed" && result.root == report.root && result.path == file.path) {
                                                            storage.fileDeleted(report.root, file.path)
                                                        }
                                                        files.refresh(fileAvailable)
                                                    }
                                                }
                                            } else null,
                                            deleteEnabled = canDelete,
                                        )
                                    }
                                    if (section == "download" || section == "task:download") {
                                        FileTransferPanel(
                                            downloadState, fileState.root, fileState.path, fileAvailable,
                                            onSelect = {}, onUpload = {}, onCancel = downloads::cancel, onSave = downloads::export,
                                            operation = "download",
                                        )
                                    }
                                    if (section == "url" || section == "task:url") {
                                        HarmonyUrlDownload(
                                            urlDownloads, urlState, urlAvailable && !deletionState.running,
                                            connected && "files.url_info" in applicationTools,
                                            applicationSession, tasksOnly = section.startsWith("task:"),
                                        )
                                    }
                                    if (section == "delete" || section == "task:delete") {
                                        FileTransferPanel(
                                            deletionState, fileState.root, fileState.path, fileAvailable,
                                            onSelect = {}, onUpload = {}, onCancel = fileDeletion::cancel, onSave = {},
                                            onConfirm = fileDeletion::confirm, operation = "delete",
                                        )
                                    }
                                },
                            )
                        }
                    }
                    RemotePage.SCREENSHOT -> pageState.SaveableStateProvider(page.name) {
                        val device = savedDevices.firstOrNull { it.id == status?.deviceId }
                        val wireless = device?.method?.let { it != ConnectionMethod.TCP } == true
                        val mirrorPort = if (wireless) device?.adbPort else device?.adbPort ?: adbPort.trim().toIntOrNull()
                        DisposableEffect(preview) {
                            onDispose {
                                previewFullscreen = false
                                preview.clear()
                            }
                        }
                        val previewSupported = "screen.preview_start" in applicationTools &&
                            "screen.preview_stop" in applicationTools
                        val previewActive = pageActive && connected && previewSupported
                        val captureReady = pageActive && connected && !adbBusy && connection == null
                        val mirrorAvailable = captureReady && applicationSession != null &&
                            ((mirrorPort != null && mirrorPort in 1..65535) ||
                                (wireless && !device?.wirelessGuid.isNullOrBlank()))
                        val lowPreview by preview.state.collectAsState()
                        val lowPreviewActive = lowPreview.running || lowPreview.stopping
                        val mirrorFailed = mirror.session == applicationSession && mirror.failed
                        LaunchedEffect(previewActive) { if (!previewActive) preview.clear() }
                        LaunchedEffect(mirrorAvailable, mirror.id, mirrorFailed, lowPreviewActive, backgroundGeneration) {
                            if (lowPreviewActive) mirrorAutoAttempted = true
                            if (mirrorAvailable && mirror.id == null && !mirrorFailed && !mirrorAutoAttempted) {
                                mirrorAutoAttempted = true
                                HarmonyMirror.start(mirrorPort, wireless, device?.wirelessGuid)
                            }
                        }
                        key(applicationSession) {
                            HarmonyScreenshot(
                                screenshots, screenshotState, decodedScreenshot, captureReady && "device.screenshot" in applicationTools,
                                preview, previewActive && captureReady,
                                previewFullscreen,
                                { previewFullscreen = it },
                                pageActive && connected && "remote.key" in applicationTools,
                                ::key,
                                remoteKeys,
                                mirrorRemoteOffset,
                                mirrorRemoteCompact,
                                floatingHome,
                                applicationSession,
                                onMirrorFullscreen = { mirrorFullscreen = true },
                                mirrorAvailable = mirrorAvailable,
                                startMirror = {
                                    mirrorAutoAttempted = true
                                    HarmonyMirror.start(mirrorPort, wireless, device?.wirelessGuid)
                                },
                                onTvInput = { showTvText = true },
                                tvInputEnabled = mirrorTvInputEnabled,
                            )
                        }
                    }
                    RemotePage.GAMEPAD -> GamepadPanel(gamepadState, gamepadEnabled && pageActive) { transform ->
                        gamepad.change(gamepadState.type, transform)
                    }
                    RemotePage.MOUSE -> pageState.SaveableStateProvider(page.name) {
                        DragMousePage(
                            mouse, connected, mouseAvailable(connected, status?.tools.orEmpty()), applicationSession,
                            pageActive && windowFocused, remember(mouse) { { sensitivity -> HarmonyMouseMotion.start(mouse, sensitivity) } },
                        )
                    }
                    RemotePage.TOUCHPAD -> pageState.SaveableStateProvider(page.name) {
                        TouchpadPanel(connected, status?.tools.orEmpty(), touchBusy, touchOutput, ::sendGesture, ::key)
                    }
                    RemotePage.SETTINGS -> pageState.SaveableStateProvider(page.name) {
                        val transparency by HarmonyMirror.transparency.collectAsState()
                        MobileRemoteSettings(
                            theme, ::setHarmonyTheme,
                            editLayout = { showLayoutEditor = true },
                            keepAwake = keepAwake,
                            onKeepAwakeChange = ::setHarmonyKeepAwake,
                            floatingTransparency = transparency,
                            onFloatingTransparencyChange = HarmonyMirror::setTransparency,
                        ) {
                            RemoteVolumeKeySettings(volumeKeys, ::setHarmonyVolumeKeys)
                            RemoteHapticSettings(keyHaptics, ::setHarmonyKeyHaptics)
                            RemoteVoiceSettings(voiceReceiver, HarmonyVoice::saveReceiver)
                        }
                    }
                    RemotePage.ABOUT -> pageState.SaveableStateProvider(page.name) {
                        ProjectAbout(version, ::openDocumentation)
                    }
                    RemotePage.HELP -> pageState.SaveableStateProvider(page.name) {
                        MobileProjectHelp(::openDocumentation)
                    }
                    RemotePage.KEYPAD -> pageState.SaveableStateProvider(page.name) {
                        CompositionLocalProvider(LocalRemoteKeySender provides remoteKeys) {
                            KeypadPanel(connected, result, ::key)
                        }
                    }
                    RemotePage.RESULTS -> pageState.SaveableStateProvider(page.name) {
                        RemoteResultsPage(result)
                    }
                    RemotePage.APP_CATALOG -> pageState.SaveableStateProvider(page.name) {
                        LaunchedEffect(catalog) { runCatching { catalog.restoreHistory() } }
                        DisposableEffect(catalog, catalogDelivery) {
                            onDispose {
                                catalog.cancel()
                                catalogDelivery.dismissPending()
                            }
                        }
                        val deliveryAvailable = appConnectionAvailable && !appManagementBusy && !installationState.busy &&
                            setOf("files.download_url", "apps.apk_info", "apps.install", "apps.info", "apps.open", "task.progress", "task.cancel")
                                .all { it in applicationTools }
                        val busy = catalogState.busy || catalogDeliveryState.busy || catalogInstallationState.busy
                        val onApk: (String) -> Unit = { address ->
                            when {
                                applicationSession != HarmonyTransport.sessionKey ->
                                    catalog.error("被控设备连接已变化，请重新读取 APK 地址。")
                                deliveryAvailable -> catalogDelivery.downloadAddress(address)
                                else -> catalog.error("已识别 APK 下载地址。请连接支持安装的被控设备后重试。")
                            }
                        }
                        CatalogBrowserPanel(
                            catalogState, busy, catalog::address, { catalog.load(it, onApk) },
                            catalog::removeRecent, catalog::cancel, onScan = { catalog.scan(onApk) },
                            onApkAddress = if (deliveryAvailable) catalogDelivery::downloadAddress else null,
                            onDownload = if (deliveryAvailable) catalogDelivery::download else null,
                            statusMessage = when {
                                !connected -> "连接被控设备后，可下载并安装列表中的 APK。"
                                !deliveryAvailable -> "当前服务暂不能下载并安装 APK。"
                                else -> "APK 由被控设备下载至服务收件箱，安装前需要确认。"
                            },
                            contentIdentity = catalogDeliveryState.info?.sha256,
                            icon = { HarmonyCatalogIcon(it) },
                        ) {
                            if (catalogDeliveryState.busy || catalogDeliveryState.message != null || catalogDeliveryState.error != null) item {
                                CatalogTransferStatus(
                                    catalogDeliveryState.busy,
                                    catalogDeliveryState.message,
                                    catalogDeliveryState.error,
                                    "取消下载",
                                    catalogDelivery::cancelDownload,
                                )
                            }
                            if (catalogDeliveryState.info != null || catalogInstallationState.phase != "idle") item(key = "catalog-apk") {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ApkInspectionPanel(ApkInspectionState(info = catalogDeliveryState.info))
                                    catalogDeliveryState.info?.let { apk ->
                                        CatalogInstallPreparation(apk.sha256, deliveryAvailable && apk.split.isNullOrEmpty(),
                                            busy, connectionKey = applicationSession, onPrepare = catalogDelivery::install)
                                    }
                                    AppInstallationPanel(
                                        catalogInstallationState, null, deliveryAvailable,
                                        catalogDelivery::install, catalogDelivery::confirm, catalogDelivery::cancelInstall,
                                        tasksOnly = true,
                                    )
                                }
                            }
                        }
                    }
                    RemotePage.APPS -> pageState.SaveableStateProvider(RemotePage.APPS.name) {
                        DisposableEffect(appCache, appManagement) {
                            onDispose {
                                appCache.dismissPending()
                                appManagement.dismissPending()
                            }
                        }
                        ApplicationsPanel(
                            apps, connected, loading, appsError, result,
                            modifier = Modifier.imePadding(),
                            onRefresh = ::loadApps,
                            onReadSizes = if ("task.progress" in applicationTools) ({ loadAppsWithSizes(true) }) else null,
                            sizing = sizing,
                            session = applicationSession,
                            favorites = shortcuts.favorites,
                            onFavorite = appDeviceId?.let { deviceId ->
                                { packageName -> updateHarmonyAppShortcuts(deviceId) { it.toggle(packageName) } }
                            },
                            onOpen = ::openApplication,
                            icon = appIcon,
                            actionsBusy = !appConnectionAvailable || appInstallBusy || appManagementBusy,
                            taskFeedbacks = appTaskFeedbacks(appManagementState, appCacheState, installationState, catalogInstallationState),
                            onClearCache = if ("apps.clear_cache" in applicationTools) {
                                { packageName -> appCache.prepare(packageName, connected && !appControlState.busy && !appManagementState.busy) }
                            } else null,
                            onUninstall = if ("apps.uninstall" in applicationTools) {
                                { packageName -> appManagement.uninstall(packageName, connected && !appControlState.busy && !appCacheState.busy, ::loadApps) }
                            } else null,
                            management = {
                                AppCachePanel(appCacheState, appConnectionAvailable && !appInstallBusy && !appControlState.busy && !appManagementState.busy, appCache::confirm)
                                AppManagementPanel(appManagementState, appConnectionAvailable && !appInstallBusy && !appControlState.busy && !appCacheState.busy, appManagement::confirm)
                                AppInstallationPanel(
                                    installationState, null, canStartFileInstall, {}, installation::confirm, installation::cancel,
                                    tasksOnly = true,
                                )
                                AppInstallationPanel(
                                    catalogInstallationState, null, appConnectionAvailable && !appManagementBusy && !installationState.busy,
                                    {}, catalogDelivery::confirm, catalogDelivery::cancelInstall, tasksOnly = true,
                                )
                            },
                            onDetails = { packageName ->
                                selectedApplication = packageName
                                navigation.navigate(RemotePage.APP_DETAILS)
                            },
                        )
                    }
                    RemotePage.APP_DETAILS -> selectedApplication?.let { packageName ->
                        val otherBusy = loading || !appConnectionAvailable || appInstallBusy ||
                            appCacheState.busy || appManagementState.busy
                        val canConfirm = appConnectionAvailable && !appInstallBusy && !appControlState.busy
                        pageState.SaveableStateProvider(page.name) {
                            ApplicationDetailsPage(
                                packageName, applicationSession, connected, applicationTools,
                                appControl, appControlState, appCache, appCacheState, appManagement, appManagementState, otherBusy,
                                canConfirmCache = canConfirm && !appManagementState.busy,
                                canConfirmManagement = canConfirm && !appCacheState.busy,
                                onOpen = { openApplication(packageName) },
                                onCache = { appCache.prepare(packageName, connected && !appControlState.busy && !appManagementState.busy) },
                                onUninstall = {
                                    appManagement.uninstall(packageName, connected && !appControlState.busy && !appCacheState.busy) {
                                        appControl.clear()
                                        loadApps()
                                        if (navigation.page == RemotePage.APP_DETAILS && selectedApplication == packageName) navigation.back()
                                    }
                                },
                                onReloadApps = ::loadApps,
                            )
                        }
                    }
                }
                TvInputFocusPrompt(showTvFocusPrompt, ::openFocusedTvInput, Modifier.align(Alignment.BottomCenter).padding(16.dp))
            }
        }
    }
}

@Composable
private fun HarmonyRemoteTheme(
    dark: Boolean,
    haptics: RemoteHaptics,
    managementBackStack: ManagementBackStack,
    content: @Composable () -> Unit,
) {
    RemoteTheme(dark) {
        CompositionLocalProvider(
            LocalRemoteHaptics provides haptics,
            LocalManagementBackStack provides managementBackStack,
            content = content,
        )
    }
}

// Both pointer input and the Compose coroutine scope run on the Harmony UI dispatcher.
private object HarmonyRemoteKeyLock : RemoteKeyLock {
    override fun <T> locked(action: () -> T): T = action()
}

private fun harmonyHomeControlTargets(tool: String) =
    HarmonyTransport.sessions.combine(HarmonyTransport.status) { session, status ->
        session?.takeIf { tool in status?.tools.orEmpty() }
    }.distinctUntilChanged().map { session ->
        if (session == null) null else runCatching { HarmonyTransport.target() }.getOrNull()
    }

@Composable
private fun RemoteControls(
    connected: Boolean,
    modelConfigured: Boolean,
    sending: Boolean,
    draft: String,
    edit: (String) -> Unit,
    feedback: RemoteFeedback,
    sendKey: (String) -> Unit,
    openResult: () -> Unit,
    submit: () -> Unit,
    volume: RemoteVolume?,
    volumeSetting: Boolean,
    setVolume: (Float) -> Unit,
    screenOn: Boolean?,
    screenBusy: Boolean,
    toggleScreen: () -> Unit,
    layout: RemoteLayout,
    openApp: (String) -> Unit,
    volumeKeysAvailable: Boolean,
    volumeSliderAvailable: Boolean,
    floating: Boolean,
    voice: VoiceSessionController?,
    beginVoice: () -> Long?,
    connectionProgress: String?,
    playback: String,
) {
    StandardMobileRemotePage(
        connected, volume, volumeSetting, setVolume,
        playback = playback, feedback = visibleRemoteFeedback(feedback),
        feedbackLabel = feedback.phase.label, feedbackError = feedback.phase == FeedbackPhase.ERROR,
        connectionProgress = connectionProgress, showResults = openResult,
        sendKey = sendKey, layout = layout, openApp = openApp,
        screenOn = screenOn,
        screenBusy = screenBusy,
        toggleScreen = toggleScreen,
        volumeKeysAvailable = volumeKeysAvailable,
        volumeSliderAvailable = volumeSliderAvailable,
        input = { modifier ->
            val textInput: @Composable (Modifier) -> Unit = { inputModifier ->
                Column(inputModifier) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RemoteTextInput(draft, edit, connected && modelConfigured && !sending, submit, "输入指令") {
                            MobileRemoteControlIcon("send", "发送文字指令")
                        }
                    }
                    if (!modelConfigured) RemoteTextModelHint()
                }
            }
            if (voice == null) textInput(modifier.testTag("remote-text-controls"))
            else RemoteVoiceInput(voice, connected, beginVoice, modifier.testTag("remote-text-controls"), textInput)
        },
        applyImePadding = !floating,
    )
}
