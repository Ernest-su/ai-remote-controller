package ernest.airc

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.combine

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class RemoteUiState(
    val status: String = "请选择或连接目标设备",
    val output: String = "",
    val busy: Boolean = false,
    val reconnecting: Boolean = false,
    val checkingAdb: Boolean = false,
    val connectingDevice: RememberedDevice? = null,
    val submitting: Boolean = false,
    val connected: Boolean = false,
    val tools: List<String> = emptyList(),
    val touchBusy: Boolean = false,
    val feedback: RemoteFeedback = RemoteFeedback(),
    val history: List<RememberedDevice> = emptyList(),
    val discovered: List<DiscoveredService> = emptyList(),
    val probedServices: List<DiscoveredService> = emptyList(),
    val adbDevices: List<DiscoveredAdbDevice> = emptyList(),
    val adbScanning: Boolean = false,
    val runtimeDiscoveryError: String? = null,
    val adbDiscoveryErrors: List<String> = emptyList(),
    val adbScanStatus: String = "打开设备页后扫描同网段 ADB",
    val adbScanDetails: String? = null,
    internal val manualConnectionTarget: ManualConnectionTarget? = null,
    val selected: String? = null,
    val version: String? = null,
    val modelConfigured: Boolean = false,
    val qr: PairingQr? = null,
    val preferRoot: Boolean = false,
    val savingRootPreference: Boolean = false,
    val rootPreferenceFeedback: String = "",
    val keyHapticsEnabled: Boolean = true,
    val volumeKeysEnabled: Boolean = true,
    val keepAwake: Boolean = false,
    val floatingRemoteTransparency: Int = RemoteDimensions.FloatingRemoteDefaultTransparency,
    val runtimeUid: Int? = null,
    val remoteLayout: RemoteLayout = RemoteLayout(),
    val routines: List<QuickRoutine> = emptyList(),
    val shortcuts: AppShortcuts = AppShortcuts(),
    val apps: List<InstalledApp> = emptyList(),
    val appsLoading: Boolean = false,
    val appsSizing: Boolean = false,
    val appsError: String? = null,
    val deviceInfo: DeviceInfo? = null,
    val deviceInfoLoading: Boolean = false,
    val deviceInfoError: String? = null,
) {
    internal val manuallyConnectingRemote: Boolean
        get() = busy && (connectingDevice != null || qr != null)
}

internal data class OnlineRuntimeReleaseState(
    val checking: Boolean = false,
    val message: String = "",
    val verified: Pair<RuntimeRelease, SignedRuntimeManifest>? = null,
)

class RemoteViewModel @JvmOverloads constructor(application: Application, private val connectionTimeoutMillis: Long = 900_000,
    private val adbConnectionFactory: (suspend (RememberedDevice) -> AdbSession)? = null) : AndroidViewModel(application) {
    private val store = DeviceStore(application)
    private val connector = AdbConnector(application)
    private val installer = RuntimeInstaller(application)
    private val onlineReleaseState = MutableStateFlow(OnlineRuntimeReleaseState())
    internal val onlineRuntimeRelease = onlineReleaseState.asStateFlow()
    private var onlineReleaseCheck: Job? = null
    private val runtime = RuntimeConnection { application.resources.configuration.locales[0].toLanguageTag() }
    internal val runtimeSession = runtime.session
    internal val voice = AndroidVoiceController(application, viewModelScope, runtime)
    val tvInput = TvInputController(viewModelScope, getApplication(), runtime, { state.value.selected }) {
        val record = state.value.history.find { it.id == state.value.selected } ?: error("请先选择电视")
        val host = record.host ?: error("没有保存电视地址")
        val port = record.adbPort ?: error("请先在设备页通过 ADB 连接电视")
        record.wirelessGuid?.let { connector.wireless(it, host, port) } ?: connector.tcp(host, port)
    }
    val screenshots = ScreenshotController(viewModelScope, runtime::screenshot)
    val screenPreview = ScreenPreviewController(viewModelScope, runtime)
    val ascrcpyPreview = AscrcpyPreviewController(getApplication(),viewModelScope) {
        val record=state.value.history.find{it.id==state.value.selected} ?: error("请先选择目标设备")
        val host=record.host ?: error("没有保存目标地址")
        val port=record.adbPort ?: error("请先在设备页通过 ADB 连接此设备")
        record.wirelessGuid?.let{connector.wireless(it,host,port)} ?: connector.tcp(host,port)
    }
    val uploadDraft = UploadDraftController()
    val transfers = FileTransferController(viewModelScope, runtime)
    val urlDownloads = UrlDownloadController(viewModelScope, runtime)
    val downloadDirectories = FileBrowserController(viewModelScope, runtime)
    val batchTransfers = BatchTransferController(viewModelScope, runtime, application.cacheDir)
    val files = FileBrowserController(viewModelScope,runtime)
    val schedules = ScheduleController(viewModelScope, runtime)
    val quickRoutines = QuickRoutineController(viewModelScope, runtime, readRoutineHistory(), ::writeRoutineHistory)
    val screenPower = ScreenPowerController(viewModelScope, runtime, ::showMessage)
    val remoteVolume = RemoteVolumeController(viewModelScope, runtime, { feedback(FeedbackPhase.ERROR, it) })
    val mediaControl = MediaControlController(viewModelScope, runtime)
    val virtualGamepad = VirtualGamepadController(viewModelScope, runtime)
    val mouse = MouseController(viewModelScope, runtime)
    val remoteKeys = RemoteKeyController(viewModelScope, runtime, ::showMessage)
    val gamepad = GamepadController(viewModelScope, runtime)
    val storageAnalysis = StorageAnalysisController(viewModelScope, runtime)
    val appIcons = AppIconController(viewModelScope, runtime)
    val appInstallation = AppInstallationController(viewModelScope, runtime)
    val appCatalog = AppCatalogController(application, viewModelScope)
    val catalogDelivery = CatalogDeliveryController(viewModelScope, runtime, appInstallation)
    val apkInspection = ApkInspectionController(viewModelScope, runtime)
    val filePreviews = FilePreviewClient(runtime)
    val textFiles = FileTextController(viewModelScope, runtime)
    val fileMedia = FileMediaController(viewModelScope,runtime)
    val appControl = AppControlController(viewModelScope,runtime)
    val appManagement = AppManagementController(viewModelScope,runtime)
    val systemObservation = SystemObservationController(viewModelScope,runtime)
    val systemActions = SystemActionController(viewModelScope,runtime,systemObservation::clear)
    val appCache = AppCacheController(viewModelScope,runtime)
    val diagnostics = NetworkDiagnostics(viewModelScope)
    internal val profiles = ModelProfileController(EncryptedModelProfileStore(application), ModelCatalogClient(), viewModelScope)
    private val adbSessionMutable = MutableStateFlow<AdbSession?>(null)
    private val adbStatusMutable = MutableStateFlow("按需自动连接")
    val adbStatus = adbStatusMutable.asStateFlow()
    private var adb: AdbSession? = null
        set(value) { field = value; adbSessionMutable.value = value }
    private var automaticReconnectEnabled = true
    private var recoveryForeground = true
    private var automaticTarget: RememberedDevice? = null
    private var connectionAutomatic = false
    private val adbMutex = Mutex()
    private var connectionJob: Job? = null
    private var connectionRetirement: Job? = null
    private var connectionGeneration = 0L
    private val deploymentLocks = mutableMapOf<String, Mutex>()
    private var lastConnectionFailure = "连接未完成"
    private val automaticConnection = AutomaticConnection(viewModelScope, cooldownMillis = 30_000, onRetry = { millis ->
        if (automaticReconnectEnabled && recoveryForeground && !state.value.connected && !state.value.busy) {
            mutable.update { it.copy(reconnecting = true, status = "$lastConnectionFailure，${millis / 1000} 秒后重试") }
        }
    }) { device ->
        if (automaticReconnectEnabled && recoveryForeground && !state.value.busy && !state.value.connected) {
            reconnectDevice(device, automatic = true)
            connectionJob?.join()
        }
        state.value.connected || !automaticReconnectEnabled || !recoveryForeground
    }
    private fun startAutomaticRecovery(device: RememberedDevice, initialDelayMillis: Long = 0) {
        automaticTarget = device
        if (!automaticReconnectEnabled || state.value.connected) return
        mutable.update { it.copy(reconnecting = true, connectingDevice = device) }
        if (recoveryForeground) automaticConnection.start(device, initialDelayMillis)
    }
    fun setConnectionForeground(foreground: Boolean) {
        recoveryForeground = foreground
        screenPower.setForeground(foreground)
        if (!foreground) {
            mouse.stop()
            automaticConnection.stop()
            if (connectionAutomatic && !state.value.connected) {
                retireConnection()
                runtime.disconnect()
            }
        } else if (automaticReconnectEnabled && !state.value.connected) {
            automaticTarget?.let { if (automaticConnection.isRunning) automaticConnection.wake() else startAutomaticRecovery(it) }
        }
    }
    private var adbScanJob: Job? = null
    private var adbScanGeneration = 0L
    private var deviceInfoJob: Job? = null
    private var deviceInfoGeneration = 0L
    private var appsJob: Job? = null
    private var appsGeneration = 0L
    private var gestureGeneration = 0L
    private val feedbackGeneration = AtomicLong()
    private val releasePreferences = application.getSharedPreferences("runtime-release", android.content.Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(RemoteUiState(history = store.read(), preferRoot = releasePreferences.getBoolean("prefer-root", false),
        keyHapticsEnabled = application.getSharedPreferences("remote-controls", android.content.Context.MODE_PRIVATE).getBoolean("key-haptics", true),
        volumeKeysEnabled = application.getSharedPreferences("remote-controls", android.content.Context.MODE_PRIVATE).getBoolean("volume-keys", true),
        keepAwake = application.getSharedPreferences("remote-controls", android.content.Context.MODE_PRIVATE).getBoolean("keep-awake", false),
        floatingRemoteTransparency = application.getSharedPreferences("remote-controls", android.content.Context.MODE_PRIVATE)
            .getInt("floating-transparency", RemoteDimensions.FloatingRemoteDefaultTransparency).coerceIn(RemoteDimensions.FloatingRemoteMinTransparency, RemoteDimensions.FloatingRemoteMaxTransparency)))
    val state = mutable.asStateFlow()
    private val discovery = ServiceDiscovery(application, RUNTIME_SERVICE_TYPE,
        onFound = { service ->
            if (service.attributes["protocol"] == PROTOCOL_VERSION.toString()) mutable.update {
                it.copy(discovered = it.discovered.filterNot { old -> old.name == service.name } + service)
            }
            if (automaticReconnectEnabled && !state.value.connected && automaticTarget?.host == service.host) automaticConnection.wake()
        },
        onLost = { name -> mutable.update { it.copy(discovered = it.discovered.filterNot { service -> service.name == name }) } },
        onError = { error -> mutable.update { it.copy(runtimeDiscoveryError = "遥控服务 mDNS：$error") } },
    )
    init {
        viewModelScope.launch {
            adbSessionMutable.collectLatest { session ->
                if (session == null) adbStatusMutable.value = "按需自动连接"
                else session.client.state.collect { connection ->
                    adbStatusMutable.value = if (connection is ernest.ascrcpy.adb.AdbConnectionState.Connected) "已连接" else "按需自动连接"
                    if (connection !is ernest.ascrcpy.adb.AdbConnectionState.Connected && adb === session) {
                        adb = null; session.close()
                    }
                }
            }
        }
        discovery.start()
        viewModelScope.launch {
            runtime.connected.collect { connected ->
                val lostConnection = state.value.connected && !connected
                if (!connected) { deviceInfoGeneration++; deviceInfoJob?.cancel(); appsGeneration++; appsJob?.cancel(); gestureGeneration++ }
                if (!connected) mutable.update { it.copy(connected = false, tools = emptyList(), touchBusy = false, deviceInfo = null, deviceInfoLoading = false, deviceInfoError = null, apps = emptyList(), appsLoading = false, appsSizing = false, appsError = null) }
                if (lostConnection && automaticReconnectEnabled) {
                    (automaticTarget ?: state.value.history.find { it.id == state.value.selected })?.let { startAutomaticRecovery(it) }
                }
            }
        }
        val lastId = releasePreferences.getString("last-connected-device", null)
        (state.value.history.find { it.id == lastId } ?: state.value.history.filter { it.runtimePort != null }.maxByOrNull { it.lastConnectedAt })
            ?.let { startAutomaticRecovery(it) }
    }
    private val sessionCleanup = viewModelScope.launch {
        runtime.session.collectLatest { session ->
            if (session == null) {
                quickRoutines.cancel(); schedules.clear(); tvInput.cancel(); appIcons.clear(); screenshots.clear(); screenPreview.clear(); ascrcpyPreview.stop(); files.clear(); urlDownloads.clear(keepUnsubmittedDraft = true); downloadDirectories.clear(); transfers.clear(); fileMedia.clear(); appManagement.clear(); appControl.clear(); appCache.clear(); systemActions.clear(); systemObservation.clear(); catalogDelivery.clear(); apkInspection.clear(); appInstallation.clear(); storageAnalysis.clear(); mediaControl.clear(); gamepad.clear(); virtualGamepad.clear(); mouse.stop(); remoteKeys.cancelAll()
            }
        }
    }

    private fun feedback(phase: FeedbackPhase, text: String = "", token: Long? = null): Long {
        val generation = token ?: feedbackGeneration.incrementAndGet()
        mutable.update {
            if (generation != feedbackGeneration.get()) it
            else {
                val previous = if (token == null) RemoteFeedback(revision = it.feedback.revision) else it.feedback
                it.copy(feedback = previous.updated(phase, text))
            }
        }
        return generation
    }
    private fun progress(token: Long, event: RuntimeProgress) {
        progressPhase(event.phase)?.let { feedback(it, event.text, token) }
    }
    fun setKeyHapticsEnabled(enabled: Boolean) {
        getApplication<Application>().getSharedPreferences("remote-controls", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("key-haptics", enabled).apply()
        mutable.update { it.copy(keyHapticsEnabled = enabled) }
    }
    fun setVolumeKeysEnabled(value: Boolean) {
        getApplication<Application>().getSharedPreferences("remote-controls", android.content.Context.MODE_PRIVATE).edit().putBoolean("volume-keys", value).apply()
        if (!value) releaseHardwareKeys()
        mutable.update { it.copy(volumeKeysEnabled = value) }
    }
    fun setKeepAwake(value: Boolean) {
        getApplication<Application>().getSharedPreferences("remote-controls", android.content.Context.MODE_PRIVATE).edit().putBoolean("keep-awake", value).apply()
        mutable.update { it.copy(keepAwake = value) }
    }
    fun setFloatingRemoteTransparency(value: Int) {
        val bounded = value.coerceIn(RemoteDimensions.FloatingRemoteMinTransparency, RemoteDimensions.FloatingRemoteMaxTransparency)
        getApplication<Application>().getSharedPreferences("remote-controls", android.content.Context.MODE_PRIVATE)
            .edit().putInt("floating-transparency", bounded).apply()
        mutable.update { it.copy(floatingRemoteTransparency = bounded) }
    }
    private var hardwareRemoteActive = false
    private val hardwarePresses = mutableMapOf<Int, String>()
    fun hardwareRemoteActive(value: Boolean) { hardwareRemoteActive = value; if (!value) releaseHardwareKeys() }
    fun releaseHardwareKeys() { hardwarePresses.values.forEach { remoteKeys.up(it, true) }; hardwarePresses.clear() }
    fun hardwareVolume(event: android.view.KeyEvent): Boolean {
        if (event.keyCode !in listOf(android.view.KeyEvent.KEYCODE_VOLUME_UP, android.view.KeyEvent.KEYCODE_VOLUME_DOWN)) return false
        // Consume the matching release even if the setting or connection changed mid-press.
        if (event.action == android.view.KeyEvent.ACTION_UP) {
            hardwarePresses.remove(event.keyCode)?.let { remoteKeys.up(it, event.isCanceled); return true }
            return hardwareRemoteActive && state.value.volumeKeysEnabled && state.value.connected
        }
        if (!hardwareRemoteActive || !state.value.volumeKeysEnabled || !state.value.connected) return false
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            remoteKeys.down(if (event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP) "volume_up" else "volume_down")?.let { hardwarePresses[event.keyCode] = it }
        }
        return true
    }
    fun showMessage(message: String) {
        mutable.update { it.copy(output = message) }
        feedback(FeedbackPhase.ERROR, message)
    }
    fun scanAdbDevices(servicePort: Int = 9876, debugPort: Int = 5555) {
        cancelAdbScan()
        if (state.value.runtimeDiscoveryError != null) startDiscovery()
        adbScanJob = viewModelScope.launch {
            lanScanRanges(getApplication()).collectLatest { range ->
                val generation = ++adbScanGeneration
                mutable.update { it.copy(adbDiscoveryErrors = emptyList()) }
                if (range == null) {
                    mutable.update { it.copy(adbDevices = emptyList(), probedServices = emptyList(), adbScanning = false, adbScanDetails = null, adbScanStatus = "请连接有可扫描 IPv4 网段的 Wi-Fi 或以太网") }
                    return@collectLatest
                }
                kotlinx.coroutines.coroutineScope {
                    val ports = listOf(debugPort, 5555).distinct()
                    val savedAdbPorts = savedTcpAdbPorts(state.value.history)
                    val scanned = java.util.concurrent.ConcurrentHashMap<Pair<String, Int>, DiscoveredAdbDevice>()
                    val advertised = java.util.concurrent.ConcurrentHashMap<String, DiscoveredAdbDevice>()
                    val wireless = java.util.concurrent.ConcurrentHashMap<String, DiscoveredAdbDevice>()
                    val resolving = mutableMapOf<String, Job>()
                    fun publish() = mutable.update { state ->
                        if (generation == adbScanGeneration) state.copy(adbDevices =
                            (advertised.values + scanned.values + wireless.values).distinctBy { Triple(it.host, it.port.takeUnless { _ -> it.wireless }, it.wireless) }.sortedWith(compareBy({ it.host }, { it.port }))) else state
                    }
                    fun reportDiscoveryError(source: String, error: String) {
                        mutable.update {
                            if (generation == adbScanGeneration) {
                                it.copy(adbDiscoveryErrors = it.adbDiscoveryErrors + "$source mDNS：$error")
                            } else it
                        }
                    }
                    val adbDiscovery = ServiceDiscovery(getApplication(), "_adb._tcp.", onFound = { service ->
                        // Verify the advertised endpoint without authorization or opening a shell.
                        if (service.host in range.hosts) {
                            resolving.remove(service.name)?.cancel()
                            resolving[service.name] = launch {
                                val device = withContext(Dispatchers.IO) {
                                    AdbSubnetProbe.probe(service.host, service.port, timeoutMs = 1500, socketFactory = range.network.socketFactory)
                                }
                                currentCoroutineContext().ensureActive()
                                if (device != null) { advertised[service.name] = device; publish() }
                            }
                        }
                    }, onLost = { name -> resolving.remove(name)?.cancel(); advertised.remove(name); publish() },
                        onError = { reportDiscoveryError("TCP ADB", it) })
                    val wirelessDiscovery = ServiceDiscovery(getApplication(), "_adb-tls-connect._tcp.", onFound = { service ->
                        if (service.host in range.hosts) {
                            wireless[service.name] = DiscoveredAdbDevice(service.host, port = service.port, wireless = true)
                            publish()
                        }
                    }, onLost = { name -> wireless.remove(name); publish() },
                        onError = { reportDiscoveryError("无线调试", it) })
                    mutable.update { it.copy(adbDevices = emptyList(), probedServices = emptyList(), adbScanning = true, adbScanStatus = "正在扫描设备…", adbScanDetails = "${range.label} · ADB ${ports.joinToString(" / ")} · 遥控服务 $servicePort") }
                    adbDiscovery.start()
                    try {
                        wirelessDiscovery.start()
                        try {
                            kotlinx.coroutines.coroutineScope {
                                launch {
                                    AdbSubnetProbe.scan(range.hosts, ports, range.network.socketFactory, savedAdbPorts) { device ->
                                        scanned[device.host to device.port] = device; publish()
                                    }
                                }
                                RuntimeSubnetProbe.scan(range.hosts, state.value.history, range.network.socketFactory, servicePort) { service ->
                                    if (generation == adbScanGeneration) {
                                        mutable.update { it.copy(probedServices = it.probedServices + service) }
                                        if (automaticReconnectEnabled && !state.value.connected && automaticTarget?.id == service.attributes["id"]) {
                                            automaticConnection.wake()
                                        }
                                    }
                                }
                            }
                            mutable.update { if (generation == adbScanGeneration) it.copy(adbScanStatus = "网段扫描已结束") else it }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { mutable.update { if (generation == adbScanGeneration) it.copy(adbScanStatus = "网段扫描失败：${e.message}") else it } }
                        finally { mutable.update { if (generation == adbScanGeneration) it.copy(adbScanning = false) else it } }
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        wirelessDiscovery.close()
                        adbDiscovery.close()
                    }
                }
            }
        }
    }
    fun cancelAdbScan() {
        adbScanGeneration++
        val wasRunning = adbScanJob?.isActive == true
        adbScanJob?.cancel()
        adbScanJob = null
        mutable.update {
            it.copy(
                adbDevices = emptyList(), probedServices = emptyList(), adbDiscoveryErrors = emptyList(), adbScanning = false,
                adbScanDetails = null,
                adbScanStatus = if (wasRunning) "扫描已停止，返回页面后重新扫描" else it.adbScanStatus,
            )
        }
    }
    fun startDiscovery() {
        mutable.update { it.copy(runtimeDiscoveryError = null) }
        discovery.start()
    }
    fun stopDiscovery() { cancelAdbScan(); discovery.close(); mutable.update { it.copy(discovered = emptyList()) } }

    /** Leave an in-flight atomic deployment its own ADB channel until it finishes or rolls back. */
    private fun retireConnection(detachAdb: Boolean = true) {
        mouse.stop()
        connectionGeneration++
        val previous = connectionJob
        connectionJob = null
        previous?.cancel()
        val retired = if (detachAdb) adb.also { adb = null } else null
        if (previous != null && !previous.isCompleted) {
            val earlier = connectionRetirement
            connectionRetirement = viewModelScope.launch {
                try {
                    earlier?.join()
                    kotlinx.coroutines.withTimeoutOrNull(100_000) { previous.join() }
                } finally {
                    retired?.close()
                }
            }
        } else retired?.close()
    }
    private fun connection(disconnectRuntime: Boolean = true, automatic: Boolean = false,
        timeoutMillis: Long = connectionTimeoutMillis, target: RememberedDevice? = automaticTarget,
        displayTarget: RememberedDevice? = target.takeIf { disconnectRuntime }, checkingAdb: Boolean = false, action: suspend () -> Unit) {
        if (automatic && state.value.busy) return
        if (!automatic) {
            if (disconnectRuntime) automaticReconnectEnabled = false
            automaticConnection.stop()
            if (disconnectRuntime) automaticTarget = target
        }
        retireConnection(detachAdb = disconnectRuntime || connectionJob?.isCompleted == false)
        val previousCleanup = connectionRetirement
        val connectionToken = connectionGeneration
        connectionAutomatic = automatic
        connectionJob = viewModelScope.launch {
            mutable.update { it.copy(busy = !automatic, reconnecting = automatic, checkingAdb = checkingAdb, connectingDevice = displayTarget, status = if (automatic) "正在自动连接设备…" else "正在连接…", qr = null) }
            val stages = ConnectionDeadline { message ->
                if (connectionToken == connectionGeneration) mutable.update { it.copy(status = message) }
            }
            // Keep this independent of blocking ADB calls and protected deployment rollback.
            val deadline = viewModelScope.launch {
                var failure: String? = null
                while (failure == null) { delay(250); stages.reportWaiting(); failure = stages.failure(timeoutMillis) }
                if (connectionToken == connectionGeneration && (state.value.busy || state.value.reconnecting)) {
                    if (!automatic) { automaticReconnectEnabled = false; automaticConnection.stop() }
                    retireConnection()
                    if (disconnectRuntime) runtime.disconnect()
                    lastConnectionFailure = stages.retryReason(timedOut = true)
                    val message = if (automatic) lastConnectionFailure else checkNotNull(failure)
                    mutable.update { it.copy(busy = false, reconnecting = automatic, checkingAdb = false, connectingDevice = if (automatic) it.connectingDevice else null, qr = null, status = message) }
                    if (!automatic) {
                        feedback(FeedbackPhase.ERROR, message)
                        if (disconnectRuntime && automaticTarget != null) {
                            automaticReconnectEnabled = true
                            startAutomaticRecovery(checkNotNull(automaticTarget), 3_000)
                        }
                    }
                }
            }
            try {
                if (disconnectRuntime) {
                    if (!automatic) {
                        feedbackGeneration.incrementAndGet()
                        mutable.update { it.copy(feedback = RemoteFeedback(revision = it.feedback.revision + 1L)) }
                    }
                    runtime.disconnect()
                }
                withContext(stages) {
                    if (previousCleanup?.isCompleted == false) {
                        mutable.update { it.copy(status = "正在结束上一次连接…") }
                        previousCleanup.join()
                    }
                    action()
                }
            }
            catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                if (connectionToken != connectionGeneration) return@launch
                lastConnectionFailure = stages.retryReason(timedOut = true)
                val message = if (automatic) lastConnectionFailure else stages.timeoutMessage()
                mutable.update { it.copy(status = message) }
                if (!automatic) feedback(FeedbackPhase.ERROR, message)
            }
            catch (e: CancellationException) { if (connectionToken == connectionGeneration) mutable.update { it.copy(status = "已取消") }; throw e }
            catch (e: Exception) {
                if (connectionToken != connectionGeneration) return@launch
                if (e is RuntimeDeviceChanged) {
                    automaticReconnectEnabled = false
                    automaticTarget = null
                    val message = e.message.orEmpty()
                    mutable.update { it.copy(reconnecting = false, connectingDevice = null, status = message) }
                    feedback(FeedbackPhase.ERROR, message)
                    return@launch
                }
                val timedOut = generateSequence<Throwable>(e) { it.cause }.any {
                    it is kotlinx.coroutines.TimeoutCancellationException || it is java.net.SocketTimeoutException
                }
                lastConnectionFailure = stages.retryReason(timedOut)
                android.util.Log.w("AircConnection", "${stages.retryReason(timedOut)}: ${e.javaClass.simpleName}: ${e.message}")
                val message = if (automatic) lastConnectionFailure else e.message ?: "连接失败"
                mutable.update { it.copy(status = message) }
                if (!automatic) feedback(FeedbackPhase.ERROR, message)
            }
            finally {
                deadline.cancel()
                if (connectionToken == connectionGeneration) {
                    connectionAutomatic = false
                    mutable.update { it.copy(busy = false, checkingAdb = false, qr = null, connectingDevice = if (automatic && !it.connected) it.connectingDevice else null) }
                    if (!automatic && (disconnectRuntime || automaticReconnectEnabled) && !state.value.connected && automaticTarget != null) {
                        automaticReconnectEnabled = true
                        startAutomaticRecovery(checkNotNull(automaticTarget), initialDelayMillis = 3_000)
                    }
                }
            }
        }
    }
    fun diagnose(host: String, port: Int) {
        val session = adb?.takeIf { it.host == host.trim() }
        val probe: (suspend () -> String)? = session?.let { selected -> { withContext(Dispatchers.IO) { selected.client.shell("id -u").text().trim().let { uid -> check(uid.toIntOrNull() != null) { "ADB 身份查询失败，请检查授权。" }; "已授权会话，UID $uid" } } } }
        if (diagnostics.state.value.running) return
        val resolved = MutableStateFlow(emptySet<String>())
        viewModelScope.launch(Dispatchers.IO) {
            resolved.value = runCatching {
                val name = host.trim().removeSurrounding("[", "]")
                java.net.InetAddress.getAllByName(name).mapNotNull { it.hostAddress }.toSet()
            }.getOrDefault(emptySet())
        }
        diagnostics.run(host, port, probe) { deviceId ->
            val found = combine(state, resolved) { current, addresses ->
                current.discovered.diagnosticAdvertisement(host, port, addresses, deviceId)
            }.mapNotNull { it }.first()
            DiagnosticStage("mDNS", DiagnosticOutcome.PASSED, null, "已观察到匹配公告：${found.name}")
        }
    }

    fun tcp(host: String, port: Int, runtimePort: Int) = connection(target = connectionTarget(host.trim(), port, runtimePort)) {
        attach(connector.tcp(host.trim(), port), ConnectionMethod.TCP, runtimePort)
    }
    fun checkAdb(host: String, port: Int) = connection(disconnectRuntime = false, target = null, checkingAdb = true) {
        connector.tcp(host, port).use { session ->
            val description = withContext(Dispatchers.IO) {
                adbAttempt(10_000, session::close) {
                    val model = session.client.shell("getprop ro.product.model").text().trim()
                    val sdk = session.client.shell("getprop ro.build.version.sdk").text().trim().toIntOrNull()
                    val abis = session.client.shell("getprop ro.product.cpu.abilist").text().trim()
                    check(sdk != null && abis.isNotBlank()) { "无法读取目标 Android 版本或 ABI" }
                    "ADB 已连接 · $model · API $sdk · $abis"
                }
            }
            mutable.update { it.copy(status = description) }
        }
    }
    fun pair(host: String, pairingPort: Int, code: String, runtimePort: Int, connectionPort: Int? = null) = connection(target = null, displayTarget = connectionTarget(host.trim(), connectionPort ?: 5555, runtimePort)) {
        mutable.update { it.copy(status = "配对并发现目标连接端口…") }
        attach(connector.pair(host.trim(), pairingPort, code, connectionPort), ConnectionMethod.WIRELESS_CODE, runtimePort)
    }
    fun qr(runtimePort: Int) = connection(target = null) {
        val qr = PairingQr()
        mutable.update { it.copy(qr = qr, status = "请用目标设备无线调试页面扫描二维码") }
        attach(connector.qr(qr), ConnectionMethod.WIRELESS_QR, runtimePort)
    }
    fun cancelConnection() {
        automaticReconnectEnabled = false; automaticConnection.stop()
        retireConnection()
        if (!state.value.connected) runtime.disconnect()
        mutable.update { it.copy(busy = false, reconnecting = false, checkingAdb = false, connectingDevice = null, qr = null, status = "已取消") }
    }

    private suspend fun attach(session: AdbSession, method: ConnectionMethod, runtimePort: Int, onlineRelease: Pair<RuntimeRelease, SignedRuntimeManifest>? = null,
        expectedDeviceId: String? = null, restoreOnline: Boolean = false, clearOnline: Boolean = false,
    ) {
        val operation = currentCoroutineContext()
        operation.ensureActive()
        if (adb !== session) adb?.close()
        adb = session
        mutable.update { it.copy(connectingDevice = connectionTarget(session.host, session.port, runtimePort), qr = null) }
        try {
            connectionStage(ConnectionStage.WAIT)
            deploymentLocks.getOrPut(session.host) { Mutex() }.withLock {
                operation.ensureActive()
                connectionStage(ConnectionStage.PREPARE)
                if (expectedDeviceId != null) installer.verifyDeviceId(session.client, expectedDeviceId, state.value.preferRoot)
                val model = withContext(Dispatchers.IO) { session.client.shell("getprop ro.product.model").text().trim() }
                val known = expectedDeviceId?.let { id -> state.value.history.find { it.id == id } } ?: state.value.history.find {
                    (session.guid != null && it.wirelessGuid == session.guid) || (it.host == session.host && it.adbPort == session.port)
                }
                val adbRecord = RememberedDevice(known?.id ?: "adb:${session.guid ?: "${session.host}:${session.port}"}",
                    model.ifBlank { known?.name ?: "AI 设备" }, method, session.host, session.port, session.guid,
                    known?.runtimePort, System.currentTimeMillis())
                automaticTarget = adbRecord.copy(runtimePort = runtimePort)
                // A successful ADB session survives an interrupted or failed deployment.
                val history = withContext(Dispatchers.IO) { store.remember(adbRecord) }
                mutable.update { it.copy(history = history, connectingDevice = history.firstOrNull { record -> record.id == adbRecord.id } ?: adbRecord) }
                val signed = onlineRelease?.second
                val savedRelease = expectedDeviceId?.takeIf { restoreOnline }?.let { installer.savedRelease(it) }
                val release = installer.install(session.client, runtimePort = runtimePort, preferRoot = state.value.preferRoot,
                    savedOnlineRelease = onlineRelease?.first ?: savedRelease,
                ) { message -> if (operation.isActive) mutable.update { it.copy(status = message) } }
                operation.ensureActive()
                mutable.update { it.copy(status = "启动目标服务…") }
                val actualPort = installer.start(session.client, runtimePort, state.value.preferRoot)
                try {
                    attachRuntime(session.host, actualPort, method, session.port, session.guid, model, previousId = adbRecord.id, expectedRelease = release, expectedDeviceId = expectedDeviceId)
                } catch (e: RuntimeAlignmentRequired) {
                    // The file may already be current while an older executable is still running.
                    mutable.update { it.copy(status = "目标文件已对齐，正在重启旧服务…") }
                    val restartedPort = installer.restart(session.client, actualPort, state.value.preferRoot)
                    attachRuntime(session.host, restartedPort, method, session.port, session.guid, model, previousId = adbRecord.id, expectedRelease = release, expectedDeviceId = expectedDeviceId)
                }
                val deviceId = runtime.session.value?.deviceId
                if (deviceId != null && signed != null && !installer.saveRelease(deviceId, signed)) {
                    mutable.update { it.copy(status = "已连接，无法保存在线发布选择") }
                }
                if (deviceId != null && clearOnline) installer.forgetRelease(deviceId)
            }
        } catch (e: Exception) { session.close(); if (adb === session) adb = null; throw e }
    }

    private suspend fun attachRuntime(host: String, port: Int, method: ConnectionMethod?, adbPort: Int?, guid: String?, model: String?, previousId: String? = null, expectedRelease: RuntimeRelease? = null, expectedDeviceId: String? = null) {
        currentCoroutineContext().ensureActive()
        cancelDeviceInfoRead()
        mutable.update { it.copy(deviceInfo = null, deviceInfoError = null) }
        connectionStage(ConnectionStage.RUNTIME)
        quickRoutines.cancel(); schedules.clear(); tvInput.cancel(); appIcons.clear(); screenshots.clear(); screenPreview.clear(); ascrcpyPreview.stop(); files.clear(); urlDownloads.clear(keepUnsubmittedDraft = true); downloadDirectories.clear(); transfers.clear(); fileMedia.clear(); appManagement.clear(); appControl.clear(); appCache.clear(); systemActions.clear(); systemObservation.clear(); catalogDelivery.clear(); apkInspection.clear(); appInstallation.clear(); storageAnalysis.clear(); mediaControl.clear(); gamepad.clear(); virtualGamepad.clear(); mouse.stop(); remoteKeys.cancelAll()
        val savedRelease = expectedDeviceId?.takeIf { expectedRelease == null }?.let { installer.savedRelease(it) }
        val status = runtime.connect(host, port, expectedRelease ?: withContext(Dispatchers.IO) { installer.bundledRelease() },
            expectedDeviceId, alternativeRelease = savedRelease)
        val previous = state.value.history.find { it.id == status.deviceId }
        val record = RememberedDevice(status.deviceId, model?.ifBlank { null } ?: previous?.name ?: status.name ?: "AI 设备",
            method ?: previous?.method ?: ConnectionMethod.TCP, host, adbPort ?: previous?.takeIf { it.host == host }?.adbPort,
            guid ?: previous?.wirelessGuid, port, System.currentTimeMillis())
        val history = withContext(Dispatchers.IO) { store.remember(record, previousId) }
        releasePreferences.edit().putString("last-connected-device", record.id).apply()
        automaticReconnectEnabled = true
        automaticTarget = record
        tvInput.selectTarget(record.id)
        val deviceChanged = state.value.selected != record.id
        if (deviceChanged) {
            appsGeneration++
            appsJob?.cancel()
        }
        mutable.update { current ->
            val next = if (deviceChanged) current.copy(apps = emptyList(), appsLoading = false, appsSizing = false, appsError = null)
                else current
            next.copy(
                connected = true, reconnecting = false, connectingDevice = null,
                status = "已连接 ${history.first { it.id == record.id }.visibleName}",
                selected = record.id, version = status.version, tools = status.tools, runtimeUid = status.uid,
                modelConfigured = status.modelConfigured, history = history, shortcuts = readShortcuts(record.id),
                routines = readRoutines(record.id), remoteLayout = readRemoteLayout(record.id),
            )
        }
    }

    fun connectLan(host: String, port: Int) {
        val target = RememberedDevice("pending:$host:$port", host, ConnectionMethod.TCP,
            host = host, runtimePort = port, lastConnectedAt = 0)
        connection(target = null, displayTarget = target) {
            attachRuntime(host, port, method = null, adbPort = null, guid = null, model = null)
        }
    }

    fun discovered(service: DiscoveredService, adbPort: Int? = null, expectedDeviceId: String? = null) {
        val id = service.attributes["id"]?.takeIf(String::isNotBlank) ?: expectedDeviceId
        val known = state.value.history.firstOrNull { it.id == id }
        val savedPort = known?.takeIf { it.host == service.host }?.adbPort
        val debugPort = if (known?.wirelessGuid != null) savedPort else adbPort ?: savedPort
        val target = known?.copy(host = service.host, runtimePort = service.port, adbPort = debugPort)
            ?: RememberedDevice(
                id ?: "adb:${service.host}:${debugPort ?: 5555}",
                service.attributes["name"]?.takeIf(String::isNotBlank) ?: service.name.ifBlank { service.host },
                ConnectionMethod.TCP,
                host = service.host, adbPort = debugPort ?: 5555, runtimePort = service.port, lastConnectedAt = 0,
            )
        connection(target = target) {
            adb?.close(); adb = null
            connectWithDeploymentFallback(service.host, service.port, debugPort, target.wirelessGuid,
                target.method, service.attributes["name"], id, savedTcpPort = savedPort)
        }
    }

    fun reconnect(device: RememberedDevice) = reconnectDevice(device, automatic = false)

    private fun reconnectDevice(device: RememberedDevice, automatic: Boolean) = connection(automatic = automatic, target = device) {
        adb?.close(); adb = null
        // Reuse LAN only after its running bytes match a locally trusted release.
        val discoveries = state.value.let { it.discovered + it.probedServices }
        val live = preferredDiscoveredService(discoveries.filter { it.attributes["id"] == device.id }, device)
        val host = live?.host ?: device.host ?: error("没有保存目标地址")
        val port = live?.port ?: device.runtimePort ?: 9876
        val discoveredPorts = state.value.adbDevices.filter { it.host == host && !it.wireless }.map { it.port }
        val discoveredPort = (discoveredPorts.firstOrNull { it == device.adbPort } ?: discoveredPorts.singleOrNull())
            .takeIf { device.method == ConnectionMethod.TCP }
        val savedPort = device.adbPort.takeIf { host == device.host }
        val debugPort = discoveredPort ?: savedPort
        connectWithDeploymentFallback(host, port, debugPort, device.wirelessGuid, device.method, device.name,
            device.id.takeUnless { it.startsWith("adb:") }, savedTcpPort = savedPort)
    }

    private suspend fun connectWithDeploymentFallback(
        host: String, port: Int, adbPort: Int?, guid: String?, method: ConnectionMethod, name: String?,
        expectedDeviceId: String?, savedTcpPort: Int?,
    ) {
        val tcpPorts = if (expectedDeviceId == null) listOf(adbPort ?: 5555)
            else tcpAdbRecoveryPorts(adbPort, savedTcpPort)
        val target = ManualConnectionTarget(host, if (guid == null) tcpPorts.first() else adbPort ?: 5555, port)
        mutable.update { it.copy(connectingDevice = (it.connectingDevice ?: connectionTarget(host, target.adbPort, port)).copy(host = host, runtimePort = port)) }
        connectLanOrDeploy(target,
            connectRuntime = { attachRuntime(host, port, method, adbPort, guid, name, expectedDeviceId = expectedDeviceId) },
            deploy = {
                val endpoint = connectionTarget(host, target.adbPort, port).copy(method = method, wirelessGuid = guid)
                val session = if (guid == null) {
                    connectTcpRecovery(tcpPorts) { candidate ->
                        val candidateEndpoint = endpoint.copy(adbPort = candidate)
                        adbConnectionFactory?.invoke(candidateEndpoint) ?: connector.tcp(host, candidate)
                    }
                } else {
                    adbConnectionFactory?.invoke(endpoint) ?: connector.wireless(guid, host, adbPort)
                }
                attach(session, if (guid == null) ConnectionMethod.TCP else method, port,
                    expectedDeviceId = expectedDeviceId, restoreOnline = true)
            },
            onDeploying = { message -> mutable.update { it.copy(status = if (!connectionAutomatic) message
                else if (message.startsWith("被控端程序")) "被控端版本不一致，正在准备更新…" else "遥控服务未连接，正在尝试 ADB…") } },
            onDeploymentFailed = { failed -> if (!connectionAutomatic) mutable.update { it.copy(manualConnectionTarget = failed) } },
        )
    }

    internal fun consumeManualConnectionTarget(target: ManualConnectionTarget) {
        mutable.update { if (it.manualConnectionTarget == target) it.copy(manualConnectionTarget = null) else it }
    }

    fun rename(id: String, name: String) { viewModelScope.launch {
        try {
            val history = withContext(Dispatchers.IO) { store.rename(id, name) }
            mutable.update { it.copy(history = history) }
        } catch (e: Exception) { mutable.update { it.copy(status = e.message ?: "无法保存设备显示名") } }
    } }

    fun forget(id: String) {
        if (automaticTarget?.id == id) {
            automaticTarget = null
            automaticReconnectEnabled = false
            automaticConnection.stop()
            if (!state.value.connected && connectionAutomatic) {
                retireConnection()
                runtime.disconnect()
            }
            if (state.value.reconnecting) {
                mutable.update { it.copy(reconnecting = false, connectingDevice = null, status = "已停止自动重连") }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            val history = store.remove(id)
            installer.forgetRelease(id)
            listOf("app-shortcuts", "quick-routines", "remote-layout").forEach { file ->
                getApplication<Application>().getSharedPreferences(file, android.content.Context.MODE_PRIVATE).edit().remove(id).apply()
            }
            LauncherActions.forget(getApplication(), id)
            quickRoutines.forget(id)
            mutable.update { it.copy(history = history, shortcuts = if (it.selected == id) AppShortcuts() else it.shortcuts, routines = if (it.selected == id) emptyList() else it.routines, remoteLayout = if (it.selected == id) RemoteLayout() else it.remoteLayout) }
        }
    }
    private fun execute(feedbackToken: Long? = null, action: suspend () -> String) {
        val session = runtime.session.value
        viewModelScope.launch {
            try {
                val result = action()
                if (session == null || runtime.session.value != session) return@launch
                if (result.isNotBlank()) mutable.update { it.copy(output = result) }
                if (feedbackToken != null) feedback(FeedbackPhase.COMPLETE, result, feedbackToken)
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (session == null || runtime.session.value != session) return@launch
                val message = e.message ?: "执行失败"
                mutable.update { it.copy(output = message) }
                if (feedbackToken != null) feedback(FeedbackPhase.ERROR, message, feedbackToken)
                else feedback(FeedbackPhase.ERROR, message)
            }
        }
    }
    fun key(key: String) {
        if (!state.value.connected) return
        val send = runCatching { runtime.toolWriter() }.getOrNull() ?: return
        execute { send("remote.key", buildJsonObject { put("key", key) }) }
    }
    internal fun leaveDeviceInformation() {
        cancelDeviceInfoRead()
        if (systemObservation.state.value.loading) systemObservation.clear()
        systemActions.cancelPreparation()
    }

    private fun cancelDeviceInfoRead() {
        deviceInfoGeneration++
        deviceInfoJob?.cancel()
        deviceInfoJob = null
        mutable.update { it.copy(deviceInfoLoading = false) }
    }

    fun refreshDeviceInfo() {
        if (!state.value.connected || state.value.deviceInfoLoading) return
        val send = runCatching { runtime.toolWriter() }.getOrNull() ?: return
        val deviceId = state.value.selected
        val generation = ++deviceInfoGeneration
        mutable.update { it.copy(deviceInfoLoading = true, deviceInfoError = null) }
        deviceInfoJob = viewModelScope.launch {
            try {
                val result = send("device.info", buildJsonObject {})
                val info = Json { ignoreUnknownKeys = true }.decodeFromString<DeviceInfo>(result)
                mutable.update { if (generation == deviceInfoGeneration && it.connected && it.selected == deviceId) it.copy(deviceInfo = info) else it }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                mutable.update { if (generation == deviceInfoGeneration && it.connected && it.selected == deviceId) it.copy(deviceInfo = null,
                    deviceInfoError = e.message ?: "无法查询设备信息") else it }
            } finally {
                mutable.update { if (generation == deviceInfoGeneration) it.copy(deviceInfoLoading = false) else it }
            }
        }
    }
    fun gesture(tool: String, arguments: kotlinx.serialization.json.JsonObject): Boolean {
        if (!state.value.connected || state.value.touchBusy || tool !in state.value.tools) return false
        val send = runCatching { runtime.toolWriter() }.getOrNull() ?: return false
        val generation = ++gestureGeneration
        mutable.update { it.copy(touchBusy = true) }
        val token = feedback(FeedbackPhase.TOOL)
        execute(token) {
            try { send(tool, arguments) }
            finally { mutable.update { if (generation == gestureGeneration) it.copy(touchBusy = false) else it } }
        }
        return true
    }
    fun listApps() = listAppsInternal(false)
    fun listAppSizes() = listAppsInternal(true)
    private fun listAppsInternal(includeSizes: Boolean) {
        if (!state.value.connected || state.value.appsLoading || (includeSizes && state.value.appsSizing)) return
        val send=runCatching { runtime.toolWriter() }.getOrNull() ?: return
        appsJob?.cancel()
        val generation=++appsGeneration
        val deviceId=state.value.selected
        mutable.update { it.copy(appsLoading=true, appsSizing=false, appsError=null) }
        appsJob=viewModelScope.launch {
            try {
                val output=send("apps.list",buildJsonObject { if(includeSizes) put("includeSizes",true) })
                val apps=decodeInstalledApps(output)
                if(generation==appsGeneration && state.value.connected && state.value.selected==deviceId) {
                    appIcons.updateApps(apps)
                    mutable.update { it.copy(apps=apps,appsLoading=false,appsSizing=includeSizes,shortcuts=readShortcuts(deviceId)) }
                }
                if(includeSizes) {
                    val measured=awaitAppSizes(output,send) { partial ->
                        if(generation==appsGeneration && state.value.connected && state.value.selected==deviceId)
                            mutable.update { it.copy(apps=mergeAppSizes(it.apps,partial,complete=false)) }
                    }
                    if(measured!=null && generation==appsGeneration && state.value.connected && state.value.selected==deviceId)
                        mutable.update { it.copy(apps=mergeAppSizes(it.apps,measured)) }
                }
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { if(generation==appsGeneration) mutable.update { it.copy(appsError=e.message ?: "无法查询应用列表") } }
            finally { if(generation==appsGeneration) mutable.update { it.copy(appsLoading=false,appsSizing=false) } }
        }
    }
    private fun readRemoteLayout(device: String?): RemoteLayout {
        if (device == null) return RemoteLayout()
        return runCatching { Json.decodeFromString<RemoteLayout>(getApplication<Application>().getSharedPreferences("remote-layout", 0).getString(device, "{}")!!).takeIf { it.valid() } ?: RemoteLayout() }.getOrDefault(RemoteLayout())
    }
    fun saveRemoteLayout(layout: RemoteLayout, device: String? = state.value.selected) {
        if (device == null || state.value.selected != device || !layout.valid()) return
        getApplication<Application>().getSharedPreferences("remote-layout", 0).edit().putString(device, Json.encodeToString(layout)).apply()
        mutable.update { if (it.selected == device) it.copy(remoteLayout = layout) else it }
    }
    fun addRemoteShortcut(shortcut: RemoteShortcut) {
        val layout = state.value.remoteLayout
        saveRemoteLayout(layout.copy(shortcuts = layout.shortcuts + shortcut))
    }
    private val pendingLauncher = MutableStateFlow<LauncherShortcutDraft?>(null)
    internal val launcherDraft = pendingLauncher.asStateFlow()
    fun pinLauncher(kind: String, value: String, label: String) {
        val id = state.value.selected ?: return
        val target = state.value.history.find { it.id == id }?.visibleName ?: return
        val saved = LauncherActions.all(getApplication()).find { it.device == id && it.kind == kind && it.value == value }
        pendingLauncher.value = LauncherShortcutDraft(java.util.UUID.randomUUID().toString(), id, target, kind, value,
            saved?.label ?: "$target · $label", saved?.icon ?: "default")
    }
    internal fun dismissLauncher() { pendingLauncher.value = null }
    internal fun confirmLauncher(name: String, icon: String) {
        val draft = pendingLauncher.value ?: return
        if (!validLauncherName(name) || launcherIcons.none { it.id == icon }) return
        if (state.value.selected != draft.device || state.value.history.none { it.id == draft.device } ||
            draft.kind == "routine" && readRoutines(draft.device).none { it.id == draft.value }) {
            dismissLauncher()
            showMessage("目标设备已切换或快捷操作已删除，请重新添加")
            return
        }
        runCatching { LauncherActions.pin(getApplication(), draft.device, draft.kind, draft.value, name.trim(), icon) }
            .onSuccess {
                dismissLauncher()
                showMessage(if (it) "已请求添加桌面快捷方式；桌面小组件也已更新" else "桌面不支持固定快捷方式，可添加 AI 遥控小组件")
            }
            .onFailure { showMessage(it.message ?: "添加桌面入口失败") }
    }
    private var launcherJob: Job? = null
    fun receiveLauncherAction(intent: android.content.Intent?) {
        val action = LauncherActions.resolve(getApplication(), intent) ?: return
        launcherJob?.cancel()
        launcherJob = viewModelScope.launch {
            val device = state.value.history.find { it.id == action.device } ?: return@launch showMessage("该桌面入口的设备已删除")
            if (!state.value.connected || state.value.selected != action.device) {
                reconnectDevice(device, automatic = false)
                val attempt = connectionGeneration
                connectionJob?.join()
                if (connectionGeneration != attempt) return@launch
            }
            if (!state.value.connected || state.value.selected != action.device) return@launch showMessage("连接目标失败，请重新操作桌面入口")
            if (action.kind == "app") openApp(action.value)
            else readRoutines(action.device).find { it.id == action.value }?.let {
                if (!quickRoutines.start(it, true, action.device, device.visibleName)) showMessage("当前无法运行快捷操作")
            } ?: showMessage("该快捷操作已删除")
        }
    }
    fun openApp(packageName: String) {
        if (!state.value.connected) return
        val send = runCatching { runtime.toolWriter() }.getOrNull() ?: return
        val device = state.value.selected
        execute {
            val result = send("apps.open", buildJsonObject { put("package", packageName.trim()) })
            if (state.value.selected == device) updateShortcuts { it.launched(packageName.trim()) }
            result
        }
    }
    private fun readRoutineHistory(): List<RoutineExecution> {
        val value = getApplication<Application>().getSharedPreferences("quick-routine-history", 0).getString("runs", null) ?: return emptyList()
        return runCatching { Json.decodeFromString<List<RoutineExecution>>(value).filter { it.routine.valid() && it.steps.size == it.routine.steps.size }.take(100) }.getOrDefault(emptyList())
    }
    private fun writeRoutineHistory(runs: List<RoutineExecution>) {
        getApplication<Application>().getSharedPreferences("quick-routine-history", 0).edit()
            .putString("runs", Json.encodeToString(kotlinx.serialization.builtins.ListSerializer(RoutineExecution.serializer()), runs)).apply()
    }
    private fun readRoutines(device: String?): List<QuickRoutine> {
        if (device == null) return emptyList()
        val value = getApplication<Application>().getSharedPreferences("quick-routines", android.content.Context.MODE_PRIVATE).getString(device, null) ?: return emptyList()
        return runCatching { Json.decodeFromString<List<QuickRoutine>>(value).filter { it.valid() }.distinctBy { it.id }.take(20) }.getOrDefault(emptyList())
    }
    fun saveRoutine(routine: QuickRoutine, device: String?) {
        if (device == null || state.value.selected != device || !routine.valid() || quickRoutines.state.value.busy) return
        val current = readRoutines(device)
        if (current.size >= 20 && current.none { it.id == routine.id }) return
        writeRoutines(device, current.filterNot { it.id == routine.id } + routine)
    }
    fun removeRoutine(id: String, device: String?) {
        if (device == null || state.value.selected != device || quickRoutines.state.value.busy) return
        writeRoutines(device, readRoutines(device).filterNot { it.id == id })
        quickRoutines.forget(device, id)
        LauncherActions.forget(getApplication(), device, id)
    }
    private fun writeRoutines(device: String, value: List<QuickRoutine>) {
        getApplication<Application>().getSharedPreferences("quick-routines", android.content.Context.MODE_PRIVATE).edit()
            .putString(device, Json.encodeToString(kotlinx.serialization.builtins.ListSerializer(QuickRoutine.serializer()), value)).apply()
        mutable.update { if (it.selected == device) it.copy(routines = value) else it }
    }
    private fun readShortcuts(device: String?): AppShortcuts {
        if (device == null) return AppShortcuts()
        val value = getApplication<Application>().getSharedPreferences("app-shortcuts", android.content.Context.MODE_PRIVATE).getString(device, null) ?: return AppShortcuts()
        return runCatching { Json.decodeFromString<AppShortcuts>(value) }.getOrDefault(AppShortcuts())
    }
    fun updateShortcuts(change: (AppShortcuts) -> AppShortcuts) {
        val device = state.value.selected ?: return
        val updated = change(readShortcuts(device))
        getApplication<Application>().getSharedPreferences("app-shortcuts", android.content.Context.MODE_PRIVATE).edit()
            .putString(device, Json.encodeToString(AppShortcuts.serializer(), updated)).apply()
        mutable.update { it.copy(shortcuts = updated) }
    }

    private val shareMutable = MutableStateFlow<IncomingShare?>(null)
    val incomingShare = shareMutable.asStateFlow()
    private var shareId = 0L
    fun receiveShare(intent: android.content.Intent) {
        runCatching { incomingShare(intent, ++shareId) }.getOrElse { IncomingShare(shareId, error = "无法读取分享内容，请重新分享。") }?.let { shareMutable.value = it }
    }
    fun discardShare() { shareMutable.value = null }
    suspend fun prepareSharedUpload(id: Long, uri: android.net.Uri): Boolean {
        val source = sharedUploadSource(getApplication(), uri)
        if (shareMutable.value?.id != id) return false
        check(!textFiles.state.value.open && !uploadSubmissionBlocked(transfers.state.value, batchTransfers.state.value)) {
            "请先结束当前文件操作。"
        }
        uploadDraft.select(listOf(source))
        return true
    }
    private var textSubmissionGeneration = 0L
    private val mutableCommandDraft = MutableStateFlow(CommandDraft())
    val commandDraft = mutableCommandDraft.asStateFlow()

    fun updateCommandDraft(value: String) { mutableCommandDraft.update { it.edit(value) } }

    fun stopText() {
        val send = runCatching { runtime.commandWriter() }.getOrNull() ?: return
        viewModelScope.launch { runCatching { send("cancel_text", buildJsonObject {}) }.onFailure { showMessage(it.message ?: "停止失败") } }
    }
    fun text(text: String, observeScreen: Boolean = false): Boolean {
        if (text.isBlank() || state.value.submitting) return false
        if (!state.value.connected) { showMessage("请先连接设备"); return false }
        if (!state.value.modelConfigured) { showMessage("请先在「功能 → 模型配置」配置目标设备的模型"); return false }
        val send = runCatching { runtime.textWriter(observeScreen) }.getOrNull() ?: return false
        val submission = ++textSubmissionGeneration
        val submittedDraft = mutableCommandDraft.value.takeIf { it.text == text }
        mutable.update { it.copy(output = "正在思考…", submitting = true) }
        val token = feedback(FeedbackPhase.THINKING)
        execute(token) {
            val accepted = AtomicBoolean()
            fun acceptDraft() {
                if (submission != textSubmissionGeneration || !accepted.compareAndSet(false, true)) return
                submittedDraft?.let { mutableCommandDraft.compareAndSet(it, it.edit("")) }
            }
            try {
                send(text.trim()) {
                    acceptDraft()
                    progress(token, it)
                }.also { acceptDraft() }
            }
            finally { if (submission == textSubmissionGeneration) mutable.update { it.copy(submitting = false) } }
        }
        return true
    }

    fun syncModelProfile() {
        if (!state.value.connected || state.value.busy) return
        val write = runCatching { runtime.configurationWriter() }.getOrNull() ?: return
        val target = state.value.selected
        profiles.sync(state.value.connected && !state.value.busy) { profile ->
            check(state.value.connected && !state.value.busy && target == state.value.selected) { "目标连接已改变" }
            write(profile)
            mutable.update { if (it.selected == target && it.connected && !it.busy) it.copy(modelConfigured = true) else it }
        }
    }

    fun clearTargetModel() {
        if (!state.value.connected || state.value.busy) return
        val clear = runCatching { runtime.commandWriter() }.getOrNull() ?: return
        val target = state.value.selected
        profiles.clearTarget(true) {
            clear("clear_model", buildJsonObject {})
            mutable.update { if (it.selected == target && it.connected && !it.busy) it.copy(modelConfigured = false) else it }
        }
    }

    fun configure(baseUrl: String, key: String, model: String) = execute {
        val result = runtime.request("configure", arguments = buildJsonObject {
            put("baseUrl", baseUrl.trim()); put("apiKey", key); put("model", model.trim())
        })
        mutable.update { it.copy(modelConfigured = true) }
        result
    }

    private fun connectionTarget(host: String, port: Int, runtimePort: Int): RememberedDevice {
        val known = state.value.history.singleOrNull { it.host == host && it.adbPort == port }
        return known?.copy(runtimePort = runtimePort) ?: RememberedDevice("adb:$host:$port", deviceListEntries(state.value).firstOrNull { it.host == host && it.adbDevice?.port == port }?.name ?: host, ConnectionMethod.TCP, host, port, runtimePort = runtimePort, lastConnectedAt = 0)
    }
    private suspend fun selectedAdb(): AdbSession = adbMutex.withLock {
        val record = state.value.history.find { it.id == state.value.selected } ?: error("请先选择目标设备")
        check(record.hasAdbManagementEndpoint) { "此设备尚未保存调试授权，请先连接设备" }
        val host = checkNotNull(record.host)
        val port = record.adbPort?.takeIf { it in 1..65535 }
        val guid = record.wirelessGuid?.takeIf { it.isNotBlank() }
        val generation = connectionGeneration
        suspend fun verify(session: AdbSession) {
            if (!record.id.startsWith("adb:")) {
                try {
                    installer.verifyDeviceId(session.client, record.id, state.value.preferRoot)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (generation == connectionGeneration) {
                        mutable.update { it.copy(output = error.message ?: "无法通过 ADB 核对已保存的设备") }
                    }
                    throw error
                }
            }
            check(generation == connectionGeneration && state.value.selected == record.id) { "目标连接已改变" }
        }
        adb?.let { cached ->
            if (cached.host == host && cached.port == port && cached.client.state.value is ernest.ascrcpy.adb.AdbConnectionState.Connected) {
                val responsive = try {
                    adbAttempt(3_000, cached::close) { cached.client.shell("true") }
                    true
                } catch (error: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    false
                } catch (_: Exception) {
                    false
                }
                if (responsive) {
                    try {
                        verify(cached)
                        return@withLock cached
                    } catch (error: Exception) {
                        if (adb === cached) adb = null
                        cached.close()
                        throw error
                    }
                }
            }
            if (adb === cached) adb = null
            cached.close()
        }
        val session = adbConnectionFactory?.invoke(record)
            ?: guid?.let { connector.wireless(it, host, port) } ?: connector.tcp(host, checkNotNull(port))
        try {
            verify(session)
        } catch (error: Exception) {
            session.close()
            throw error
        }
        adb = session
        val history = withContext(Dispatchers.IO) { store.remember(record.copy(host = session.host, adbPort = session.port)) }
        mutable.update { it.copy(history = history) }
        session
    }
    fun serviceStatus() = connection(disconnectRuntime = false) {
        val output = installer.status(selectedAdb().client, state.value.preferRoot)
        mutable.update { it.copy(output = output, status = "已查询目标服务状态") }
    }
    private suspend fun saveRootPreference(value: Boolean) {
        withContext(Dispatchers.IO) {
            check(releasePreferences.edit().putBoolean("prefer-root", value).commit()) { "无法保存 root 设置" }
        }
        mutable.update { it.copy(preferRoot = value) }
    }

    fun setPreferRoot(value: Boolean) {
        val current = state.value
        if (current.busy || current.savingRootPreference) return
        val target = current.history.firstOrNull { it.id == current.selected }
        val session = runtimeSession.value
        if (current.connected && session != null && target?.hasAdbManagementEndpoint == true) {
            mutable.update { it.copy(rootPreferenceFeedback = "") }
            connection(disconnectRuntime = false) {
                try {
                    saveRootPreference(value)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    mutable.update { it.copy(rootPreferenceFeedback = error.message ?: "无法保存运行权限设置") }
                    throw error
                }
                if (runtimeSession.value != session) {
                    mutable.update { it.copy(rootPreferenceFeedback = "已保存，将在下次通过 ADB 部署时应用") }
                    return@connection
                }
                try {
                    restartSelectedService()
                    mutable.update { it.copy(rootPreferenceFeedback = "已保存 · ${runtimePermissionResult(value, it.runtimeUid)}") }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val reason = error.message ?: "无法重启目标服务"
                    mutable.update { it.copy(rootPreferenceFeedback = "设置已保存，未能更新目标服务：$reason") }
                    throw error
                }
            }
            return
        }
        mutable.update { it.copy(savingRootPreference = true, rootPreferenceFeedback = "正在保存运行权限设置…") }
        viewModelScope.launch {
            val feedback = try {
                saveRootPreference(value)
                "已保存，将在下次通过 ADB 部署时应用"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                error.message ?: "无法保存运行权限设置"
            }
            mutable.update { it.copy(savingRootPreference = false, rootPreferenceFeedback = feedback) }
        }
    }
    internal fun checkOnlineRuntimeRelease() {
        if (onlineReleaseState.value.checking || state.value.busy) return
        onlineReleaseState.value = OnlineRuntimeReleaseState(checking = true)
        onlineReleaseCheck = viewModelScope.launch {
            try {
                val release = kotlinx.coroutines.withTimeoutOrNull(75_000) { installer.checkOnlineRelease() }
                onlineReleaseState.value = OnlineRuntimeReleaseState(
                    message = release?.let { "在线版本 ${it.first.version} · 发布签名已验证" } ?: "在线版本检查超时",
                    verified = release,
                )
            } catch (cancelled: CancellationException) {
                onlineReleaseState.value = OnlineRuntimeReleaseState(message = "已取消在线版本检查")
                throw cancelled
            } catch (error: Exception) {
                onlineReleaseState.value = OnlineRuntimeReleaseState(message = error.message ?: "在线版本检查失败")
            }
        }
    }

    internal fun cancelOnlineRuntimeReleaseCheck() { onlineReleaseCheck?.cancel() }

    internal fun deployCheckedRuntimeRelease() {
        onlineReleaseState.value.verified?.let(::deployRuntime)
    }

    internal fun deployRuntime(onlineRelease: Pair<RuntimeRelease, SignedRuntimeManifest>? = null) {
        if (onlineReleaseState.value.checking || state.value.busy) return
        val record = state.value.history.firstOrNull { it.id == state.value.selected } ?: return
        connection(disconnectRuntime = false) {
            check(state.value.selected == record.id) { "目标设备已改变，请重新选择" }
            val session = selectedAdb()
            check(state.value.selected == record.id) { "目标设备已改变，请重新选择" }
            attach(session, record.method, record.runtimePort ?: 9876, onlineRelease,
                expectedDeviceId = record.id.takeUnless { it.startsWith("adb:") }, clearOnline = onlineRelease == null)
        }
    }

    private suspend fun restartSelectedService() {
        val operation = currentCoroutineContext()
        val session = selectedAdb()
        connectionStage(ConnectionStage.WAIT)
        deploymentLocks.getOrPut(session.host) { Mutex() }.withLock {
            operation.ensureActive()
            val record = state.value.history.find { it.id == state.value.selected } ?: error("请先选择目标设备")
            val deviceId = record.id.takeUnless { it.startsWith("adb:") }
            val release = installer.install(session.client, runtimePort = record.runtimePort ?: 9876,
                preferRoot = state.value.preferRoot, savedOnlineRelease = installer.savedRelease(record.id),
            ) { message ->
                if (operation.isActive) mutable.update { it.copy(status = message) }
            }
            val port = installer.restart(session.client, record.runtimePort ?: 9876, state.value.preferRoot)
            attachRuntime(session.host, port, record.method, session.port, session.guid, record.name,
                expectedRelease = release, expectedDeviceId = deviceId)
        }
    }
    fun restartService() = connection { restartSelectedService() }
    fun stopService() = connection(disconnectRuntime = false) {
        val session = selectedAdb()
        automaticReconnectEnabled = false
        automaticConnection.stop()
        connectionStage(ConnectionStage.WAIT)
        deploymentLocks.getOrPut(session.host) { Mutex() }.withLock {
            val result = installer.stop(session.client, state.value.preferRoot)
            runtime.disconnect()
            mutable.update { it.copy(output = result, status = "目标服务已停止") }
        }
    }
    fun disconnect() {
        automaticReconnectEnabled = false
        automaticConnection.stop()
        retireConnection()
        ascrcpyPreview.stop(); tvInput.cancel(); quickRoutines.cancel(); releaseHardwareKeys()
        runtime.disconnect(); adb?.close(); adb = null
        mutable.update { it.copy(status = "已断开", runtimeUid = null, busy = false, reconnecting = false, checkingAdb = false, connectingDevice = null, qr = null) }
    }

    override fun onCleared() {
        voice.stop()
        appCatalog.close(); catalogDelivery.close()
        mouse.stop()
        automaticConnection.stop()
        screenPreview.clear()
        ascrcpyPreview.stop()
        discovery.close(); batchTransfers.close(); transfers.close(); filePreviews.close(); textFiles.close(); runtime.close(); profiles.close(); adb?.close()
        super.onCleared()
    }
}
