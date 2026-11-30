package ernest.airc

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import androidx.lifecycle.repeatOnLifecycle

@Composable
internal fun RemoteApp(model: RemoteViewModel, themeMode: ThemeMode = ThemeMode.SYSTEM, onThemeChange: (ThemeMode) -> Unit = {}) {
    val state by model.state.collectAsState()
    val screenshot by model.screenshots.state.collectAsState()
    val decodedScreenshot = rememberScreenshotImage(screenshot.png) { decodePreviewBitmap(it, 2048) }
    val textDocumentOpen by remember(model) { model.textFiles.state.map { it.open }.distinctUntilChanged() }.collectAsState(false)
    var textBackRequest by rememberSaveable { mutableIntStateOf(0) }
    val gamepad by model.virtualGamepad.state.collectAsState()
    val gamepadEnabled = gamepadAvailable(state.connected, state.tools)
    val shared by model.incomingShare.collectAsState()
    var shareOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(shared?.id) { if (shared != null) shareOpen = true }
    var sharedFileForm by rememberSaveable { mutableStateOf<String?>(null) }
    var quickMenuOpen by remember { mutableStateOf(false) }
    var routinesOpen by rememberSaveable { mutableStateOf(false) }
    if (routinesOpen) QuickRoutinesPanel(state, model) { routinesOpen = false }
    var focusInputRequested by remember { mutableStateOf(false) }
    var tvInput by rememberSaveable { mutableStateOf(false) }
    if (tvInput) ManagementDialog("电视输入", "tv-input-dialog", { tvInput = false; focusInputRequested = false }, grouped = true) {
        TvInputPanel(state, model, requestEditorFocus = focusInputRequested)
    }
    var layoutEditor by rememberSaveable { mutableStateOf(false) }
    if (layoutEditor) RemoteLayoutEditor(state, model) { layoutEditor = false }
    var quickApps by rememberSaveable { mutableStateOf(false) }
    if (quickApps) LibraryDialog("常用应用", "quick-apps-dialog", { quickApps = false }, subtitle = state.history.find { it.id == state.selected }?.visibleName) { AppShortcutsPanel(state, model) }
    val launcherDraft by model.launcherDraft.collectAsState()
    launcherDraft?.let { LauncherShortcutNameDialog(it, model::confirmLauncher, model::dismissLauncher) }
    var appDetailsPackage by rememberSaveable { mutableStateOf("") }
    val navigation = rememberRemoteNavigationState()
    val page = navigation.page
    val pages = rememberSaveableStateHolder()
    val snackbar = remember { SnackbarHostState() }
    var lastGamepadError by rememberSaveable { mutableStateOf(gamepad.error) }
    LaunchedEffect(gamepad.error) {
        val error = gamepad.error
        val fresh = error != lastGamepadError
        lastGamepadError = error
        if (page == RemotePage.GAMEPAD && fresh) error?.let { snackbar.showSnackbar(it.take(240)) }
    }
    var lastNoticeRevision by remember { mutableLongStateOf(state.feedback.revision) }
    LaunchedEffect(page) { snackbar.currentSnackbarData?.dismiss() }
    LaunchedEffect(state.feedback.revision) {
        val inlineText = when (page) {
            RemotePage.REMOTE, RemotePage.TEXT -> state.feedback.text
            RemotePage.DEVICES -> state.status
            RemotePage.RESULTS -> state.output
            else -> null
        }
        val message = state.feedback.snackbarMessage(lastNoticeRevision, inlineText)
        lastNoticeRevision = state.feedback.revision
        message?.let { snackbar.showSnackbar(it.take(240)) }
    }
    var mirrorFullscreen by rememberSaveable { mutableStateOf(false) }
    val screenshotSession by model.runtimeSession.collectAsState()
    val screenshotScroll = key(screenshotSession?.deviceId, screenshotSession?.generation) { rememberScrollState() }
    var pendingScreenshotScroll by key(screenshotSession?.deviceId, screenshotSession?.generation) {
        rememberSaveable { mutableStateOf<Int?>(null) }
    }
    LaunchedEffect(page, screenshotScroll, pendingScreenshotScroll) {
        val requested = pendingScreenshotScroll ?: return@LaunchedEffect
        if (page != RemotePage.SCREENSHOT) return@LaunchedEffect
        // The mirror can briefly make the page shorter while its surface reconnects.
        val (_, scrolling) = snapshotFlow { screenshotScroll.maxValue to screenshotScroll.isScrollInProgress }
            .first { (maximum, scrolling) -> scrolling || (maximum != Int.MAX_VALUE && maximum >= requested) }
        if (!scrolling) screenshotScroll.scrollTo(requested)
        pendingScreenshotScroll = null
    }
    val isRemoteType = page in remoteTypePages
    fun navigate(target: RemotePage) {
        if (target == page) return
        if (page == RemotePage.SCREENSHOT) {
            if (target == RemotePage.DEVICES) {
                pendingScreenshotScroll = screenshotScroll.value
            } else {
                pendingScreenshotScroll = null
                screenshotScroll.dispatchRawDelta(-screenshotScroll.value.toFloat())
                pages.removeState(RemotePage.SCREENSHOT.name)
            }
            mirrorFullscreen = false
        }
        model.hardwareRemoteActive(target in remoteTypePages || target == RemotePage.SCREENSHOT)
        navigation.navigate(target)
    }
    if (shareOpen) shared?.let { share ->
        SharePanel(share, state, model,
            onClose = { shareOpen = false },
            onDevices = { shareOpen = false; navigate(RemotePage.DEVICES) },
            fileFormsAvailable = !textDocumentOpen,
            openFileForm = { form ->
                shareOpen = false
                sharedFileForm = form
                navigate(RemotePage.FILES)
            },
            onInput = { shareOpen = false; tvInput = true },
        )
    }
    val fileSelectionBack = remember { mutableStateOf<(() -> Unit)?>(null) }
    fun back() {
        if (page == RemotePage.FILES) {
            if (textDocumentOpen) {
                textBackRequest++
                return
            }
            fileSelectionBack.value?.let { cancel ->
                cancel()
                return
            }
        }
        navigate(navigation.backDestination())
    }
    BackHandler(enabled = page != RemotePage.REMOTE) { back() }

    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val remoteActive = isRemoteType || page == RemotePage.SCREENSHOT
    val focusedEditor by model.tvInput.focusedEditor.collectAsState()
    LaunchedEffect(remoteActive, state.connected, state.selected, lifecycle) {
        if (remoteActive && state.connected) lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                model.tvInput.monitorFocus()
                delay(1000)
            }
        }
    }
    DisposableEffect(remoteActive, model) {
        model.hardwareRemoteActive(remoteActive)
        onDispose { model.hardwareRemoteActive(false) }
    }
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view, lifecycle, page, state.keepAwake, state.connected) {
        val old = view.keepScreenOn
        fun update() {
            val foreground = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
            view.keepScreenOn = old || remoteScreenShouldStayOn(page, state.keepAwake, state.connected, foreground)
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, _ -> update() }
        lifecycle.addObserver(observer); update()
        onDispose { lifecycle.removeObserver(observer); view.keepScreenOn = old }
    }
    val hapticScope = rememberCoroutineScope()
    val haptics = remember(context, hapticScope) { AndroidRemoteHaptics(context, hapticScope) }
    DisposableEffect(haptics, lifecycle, state.keyHapticsEnabled, page) {
        haptics.setActive(state.keyHapticsEnabled && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) haptics.setActive(state.keyHapticsEnabled)
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) haptics.setActive(false)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); haptics.setActive(false) }
    }
    CompositionLocalProvider(LocalRemoteHaptics provides if (state.keyHapticsEnabled) haptics else LocalRemoteHaptics.current) {
    Column(Modifier.fillMaxSize().background(RemoteColors.Background).safeDrawingPadding()
        .then(if (page == RemotePage.FILES && textDocumentOpen) Modifier.imePadding() else Modifier)) {
        if (!mirrorFullscreen) {
            val connecting = state.reconnecting || state.manuallyConnectingRemote
            val badgeName = if (connecting) state.connectingDevice?.visibleName else
                state.history.find { it.id == state.selected && state.connected }?.visibleName
            MobileRemoteTopBar(
                page = page,
                onNavigateTo = { navigate(it) },
                onBack = { back() },
                connection = { compact ->
                    ConnectionBadge(
                        connected = state.connected && !connecting,
                        connecting = connecting,
                        deviceName = badgeName.orEmpty(),
                        compact = compact,
                        onClick = { navigate(RemotePage.DEVICES) },
                    )
                },
                title = if (page == RemotePage.FILES && textDocumentOpen) FILE_TEXT_EDITOR_TITLE else page.title,
                openShare = shared?.let { { shareOpen = true } },
                gamepadActions = {
                    GamepadSessionButton(gamepad, gamepadEnabled,
                        { model.virtualGamepad.start(gamepadEnabled, allowSynthetic = true) }, { model.virtualGamepad.stop() })
                    GamepadTypeSelector(gamepad, model.virtualGamepad::selectType)
                },
                homeActions = {
                    RemoteQuickMenu(quickMenuOpen, { quickMenuOpen = it },
                        onApps = { quickApps = true }, onInput = { tvInput = true },
                        onRoutines = { routinesOpen = true }, onEditLayout = { layoutEditor = true })
                },
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = if (mirrorFullscreen || page == RemotePage.FILES && textDocumentOpen) androidx.compose.ui.unit.Dp.Infinity else if (page == RemotePage.GAMEPAD) RemoteDimensions.GamepadContentWidth else 560.dp).fillMaxWidth()) {
                pages.SaveableStateProvider(page.name) {
                    when (page) {
                        RemotePage.MOUSE -> MouseScreen(state, model)
                        RemotePage.REMOTE_TYPES -> RemoteTypePicker(navigation.selectedRemoteType, ::navigate)
                        RemotePage.REMOTE -> RemoteControls(state, model) { navigate(RemotePage.RESULTS) }
                        RemotePage.DEVICES -> Devices(state, model)
                        RemotePage.MENU -> RemoteFeatureMenu(::navigate)
                        RemotePage.APP_CATALOG -> AppCatalogScreen(state, model)
                        RemotePage.APPS -> Applications(state, model) { name -> appDetailsPackage = name; navigate(RemotePage.APP_DETAILS) }
                        RemotePage.APP_DETAILS -> ApplicationDetails(appDetailsPackage, state, model) { navigate(RemotePage.APPS) }
                        RemotePage.TEXT -> TextCommands(state, model)
                        RemotePage.MODEL -> ModelSettings(state, model)
                        RemotePage.SERVICE -> ServiceSettings(state, model) { navigate(RemotePage.DEVICES) }
                        RemotePage.PERMISSIONS -> PermissionSettings(state, model)
                        RemotePage.DEVICE_INFO -> DeviceInformation(state, model)
                        RemotePage.RESULTS -> RemoteResultsPage(state.output)
                        RemotePage.HELP -> HelpScreen()
                        RemotePage.ABOUT -> AboutScreen()
                        RemotePage.SETTINGS -> MobileRemoteSettings(
                            themeMode, onThemeChange,
                            editLayout = { layoutEditor = true },
                            keepAwake = state.keepAwake,
                            onKeepAwakeChange = model::setKeepAwake,
                            floatingTransparency = state.floatingRemoteTransparency,
                            onFloatingTransparencyChange = model::setFloatingRemoteTransparency,
                        ) {
                            RemoteVolumeKeySettings(state.volumeKeysEnabled, model::setVolumeKeysEnabled)
                            VoiceSettingsPanel(model.voice)
                            RemoteHapticSettings(state.keyHapticsEnabled, model::setKeyHapticsEnabled)
                        }
                        RemotePage.TOUCHPAD -> TouchpadScreen(state, model)
                        RemotePage.GAMEPAD -> GamepadScreen(state, model)
                        RemotePage.KEYPAD -> KeypadScreen(state, model)
                        RemotePage.SCREENSHOT -> ScreenshotScreen(
                            state, model, mirrorFullscreen, { mirrorFullscreen = it }, screenshot, decodedScreenshot,
                            screenshotScroll,
                        )
                        RemotePage.MEDIA_CONTROL -> MediaControls(state, model)
                        RemotePage.SCHEDULES -> {
                            val session by model.runtimeSession.collectAsState()
                            val lifecycleState by lifecycle.currentStateFlow.collectAsState()
                            SchedulePage(
                                model.schedules, state.connected, state.apps, model::listApps,
                                target = state.history.find { it.id == (session?.deviceId ?: state.selected) },
                                connectedName = session?.deviceName,
                                foreground = lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED),
                            )
                        }
                        RemotePage.FILES -> FileBrowserScreen(state, model, textBackRequest, fileSelectionBack, sharedFileForm) { sharedFileForm = null }
                    }
                }
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter), color = RemoteColors.Brand)
            TvInputFocusPrompt(remoteActive && state.connected && focusedEditor != null && !tvInput && !quickApps && !routinesOpen && !shareOpen,
                { focusInputRequested = true; tvInput = true }, Modifier.align(Alignment.BottomCenter).padding(16.dp))
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
        }
    }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RemoteControls(state: RemoteUiState, model: RemoteViewModel, showResults: () -> Unit) {
    val draft by model.commandDraft.collectAsState()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit() {
        if (model.text(draft.text)) {
            focus.clearFocus()
            keyboard?.hide()
        }
    }
    val media by model.mediaControl.state.collectAsState()
    val mediaAvailable = "media.status" in state.tools
    ObserveMediaPlayback(state, model)
    val volume by model.remoteVolume.state.collectAsState()
    val volumeSetting by model.remoteVolume.setting.collectAsState()
    val screenOn by model.screenPower.state.collectAsState()
    val screenBusy by model.screenPower.busy.collectAsState()
    RemoteKeyLifecycle(model.remoteKeys)
    CompositionLocalProvider(LocalRemoteKeySender provides model.remoteKeys) {
        StandardMobileRemotePage(
            state.connected, volume, volumeSetting, model.remoteVolume::setFraction,
            playback = remotePlaybackLabel(state.connected, mediaAvailable, media),
            feedback = visibleRemoteFeedback(state.feedback),
            feedbackLabel = state.feedback.phase.label,
            feedbackError = state.feedback.phase == FeedbackPhase.ERROR,
            connectionProgress = state.status.takeIf { !state.connected && (state.reconnecting || state.manuallyConnectingRemote) },
            showResults = showResults, sendKey = { model.key(it) }, layout = state.remoteLayout, openApp = model::openApp,
            screenOn = screenOn,
            screenBusy = screenBusy,
            toggleScreen = model.screenPower::toggle,
            volumeKeysAvailable = "remote.key" in state.tools,
            volumeSliderAvailable = "media.volume" in state.tools,
            input = { modifier ->
                RemoteCommandInput(model.voice, state.connected, state.modelConfigured, state.submitting, draft.text, model::updateCommandDraft, ::submit, modifier)
            },
        )
    }
}

@Composable
internal fun RemoteKeyLifecycle(sender: RemoteKeySender) {
    val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) { if (!focused) sender.cancelAll() }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, sender) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE || event == androidx.lifecycle.Lifecycle.Event.ON_STOP) sender.cancelAll()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); sender.cancelAll() }
    }
}
