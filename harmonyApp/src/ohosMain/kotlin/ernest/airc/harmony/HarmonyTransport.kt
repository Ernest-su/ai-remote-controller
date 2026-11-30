package ernest.airc.harmony

import ernest.airc.AppCacheConnection
import ernest.airc.AppCacheTarget
import ernest.airc.AppControlConnection
import ernest.airc.AppControlTarget
import ernest.airc.AppManagementConnection
import ernest.airc.AppManagementTarget
import ernest.airc.AppInstallationTarget
import ernest.airc.MediaControlConnection
import ernest.airc.MediaControlTarget
import ernest.airc.BinaryArtifact
import ernest.airc.FileBrowserConnection
import ernest.airc.FileBrowserTarget
import ernest.airc.FileActionTarget
import ernest.airc.ScreenPreviewDescriptor
import ernest.airc.ScreenPreviewFrame
import ernest.airc.ScreenPreviewFraming
import ernest.airc.ScreenPreviewTarget
import ernest.airc.checkPng
import ernest.airc.requirePngDescriptor
import ernest.airc.PROTOCOL_VERSION
import ernest.airc.RuntimeProgress
import ernest.airc.RuntimeRequest
import ernest.airc.RuntimeRelease
import ernest.airc.RuntimeResponse
import ernest.airc.RuntimeStatus
import ernest.airc.SystemActionTarget
import ernest.airc.ConnectionMethod
import ernest.airc.RememberedDevice
import ernest.airc.visibleName
import ernest.airc.RuntimeAlignmentRequired
import ernest.airc.requireRuntimeAlignment
import ernest.airc.ScheduleConnection
import ernest.airc.VirtualGamepadTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.io.encoding.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
private data class SessionRequest(val session: String, val payload: String)

internal object HarmonyTransport : MediaControlConnection, ScheduleConnection, AppControlConnection, AppCacheConnection, AppManagementConnection, FileBrowserConnection {
    fun appInstallationTarget(): AppInstallationTarget = connectedTarget()

    fun catalogTarget(): CatalogTarget = connectedTarget()

    fun fileActionTarget(): FileActionTarget = connectedTarget()

    override fun fileBrowserTarget(): FileBrowserTarget = connectedTarget()

    fun previewTarget(): ScreenPreviewTarget = connectedTarget()

    fun toolWriter(): suspend (String, JsonObject) -> String = connectedTarget()::request

    fun gamepadTarget(): VirtualGamepadTarget = connectedTarget()

    override fun appManagementTarget(): AppManagementTarget = connectedTarget()

    override fun appCacheTarget(): AppCacheTarget = connectedTarget()

    override fun appControlTarget(): AppControlTarget = connectedTarget()

    override fun target(): MediaControlTarget = connectedTarget()

    fun systemActionTarget(): SystemActionTarget {
        check(endpoint.value?.uid == 0) { "目标服务需要以 root 运行" }
        return connectedTarget()
    }

    private fun connectedTarget(): ConnectedTarget {
        check(endpoint.value != null) { "请先连接设备" }
        return ConnectedTarget(checkNotNull(sessionId))
    }

    interface CatalogTarget : FileActionTarget, AppInstallationTarget

    private data class ConnectedTarget(val session: String) : MediaControlTarget, AppControlTarget, AppCacheTarget, AppManagementTarget, VirtualGamepadTarget, ScreenPreviewTarget, CatalogTarget, SystemActionTarget {
        override fun checkCurrent() {
            check(session == sessionId && endpoint.value != null) { "目标连接已改变" }
        }

        override suspend fun request(tool: String, arguments: JsonObject): String =
            send("tool", tool, arguments)

        override suspend fun read(descriptor: ScreenPreviewDescriptor, onFrame: (ScreenPreviewFrame) -> Unit) {
            checkCurrent()
            val id = nextId()
            val stream = PreviewStream(ScreenPreviewFraming(descriptor) { frame ->
                checkCurrent()
                onFrame(frame)
            }, CompletableDeferred())
            previews[id] = stream
            try {
                check(dispatch(id, "preview-open", descriptor.path)) { "无法打开连续预览" }
                withTimeout((descriptor.durationSeconds + 35L) * 1000) { stream.finished.await() }
            } finally {
                previews.remove(id)
                dispatch(id, "preview-cancel", "")
            }
        }

        override suspend fun approve(arguments: JsonObject): String =
            send("approve_app_control", null, arguments)

        override suspend fun approveCache(arguments: JsonObject): String =
            send("approve_cache", null, arguments)

        override suspend fun approveUninstall(arguments: JsonObject): String =
            send("approve_app", null, arguments)

        override suspend fun approveInstall(arguments: JsonObject): String =
            send("approve_install", null, arguments)

        override suspend fun approveFile(args: JsonObject): String =
            send("approve", null, args)

        override suspend fun approveSystem(arguments: JsonObject): String =
            send("approve_system", null, arguments)

        private suspend fun send(type: String, tool: String?, arguments: JsonObject): String {
            checkCurrent()
            val response = HarmonyTransport.request(type, tool, arguments, expectedSession = session)
            checkCurrent()
            check(response.ok) { response.error ?: "目标设备操作失败" }
            return checkNotNull(response.result)
        }
    }

    private val scheduleSession = MutableStateFlow<String?>(null)
    override val sessions = scheduleSession.asStateFlow()
    override val sessionKey: String? get() = scheduleSession.value

    override fun scheduleWriter(): suspend (String, JsonObject) -> String {
        val session = checkNotNull(sessionKey) { "请先连接设备" }
        return { kind, arguments ->
            check(sessionKey == session) { "目标连接已改变" }
            val response = request(kind, arguments = arguments)
            check(sessionKey == session) { "目标连接已改变" }
            check(response.ok) { response.error ?: "定时操作失败" }
            checkNotNull(response.result)
        }
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val endpoint = MutableStateFlow<RuntimeStatus?>(null)
    val status = endpoint.asStateFlow()
    private val notices = MutableStateFlow<String?>(null)
    val notice = notices.asStateFlow()
    data class ReconnectTarget(val deviceId: String, val name: String?)

    private val reconnectTargetState = MutableStateFlow<ReconnectTarget?>(null)
    val reconnectTarget = reconnectTargetState.asStateFlow()
    private val reconnectScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var reconnectJob: Job? = null
    private var sequence = 0
    private var sessionId: String? = null
    private var remoteAddress: String? = null

    fun connectedHost(): String? = remoteAddress?.substringBeforeLast(':')
    fun connectedPort(): Int? = remoteAddress?.substringAfterLast(':')?.toIntOrNull()
    private var opening: CompletableDeferred<RuntimeStatus>? = null
    private val screenshotExports = mutableMapOf<String, CompletableDeferred<String>>()
    private data class PreviewStream(val framing: ScreenPreviewFraming, val finished: CompletableDeferred<Unit>)
    private val previews = mutableMapOf<String, PreviewStream>()
    private val screenshots = mutableMapOf<String, CompletableDeferred<String>>()
    private val pending = mutableMapOf<String, Pending>()
    private val onlineReleases = mutableMapOf<String, RuntimeRelease>()

    suspend fun onlineReleaseFor(deviceId: String): RuntimeRelease? {
        onlineReleases[deviceId]?.let { return it }
        return try {
            withTimeoutOrNull(3000) { loadHarmonyRuntimeRelease(deviceId) }
                ?.also { onlineReleases[deviceId] = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    suspend fun setOnlineRelease(deviceId: String, selected: HarmonyVerifiedRelease?) {
        if (selected == null) onlineReleases.remove(deviceId) else onlineReleases[deviceId] = selected.release
        check(withTimeoutOrNull(3000) {
            HarmonyFileDownloads.call(nextId(), "runtime-release-save",
                harmonyRuntimeReleaseStorageRequest(deviceId, selected?.signed).toString())
        } != null) { "保存在线发布清单超时" }
    }

    fun forgetOnlineRelease(deviceId: String) {
        onlineReleases.remove(deviceId)
        dispatch("", "runtime-release-save", harmonyRuntimeReleaseStorageRequest(deviceId).toString())
    }

    private data class Pending(
        val result: CompletableDeferred<RuntimeResponse>,
        val progress: (RuntimeProgress) -> Unit,
    )

    class DeviceChanged : IllegalStateException("该地址上的设备已改变，请重新扫描")

    suspend fun connect(address: String, expectedId: String? = null): RuntimeStatus {
        close()
        notices.value = null
        return open(address, expectedId)
    }

    private suspend fun open(address: String, expectedId: String? = null): RuntimeStatus {
        val release = HarmonyAdb.bundledRelease()
        val id = nextId()
        sessionId = id
        val ready = CompletableDeferred<RuntimeStatus>()
        opening = ready
        try {
            check(dispatch(id, "connect", address)) { "无法打开网络适配器" }
            val connected = withTimeoutOrNull(16_000) { ready.await() } ?: error("连接遥控服务超时")
            check(sessionId == id) { "设备连接已断开" }
            if (expectedId != null && connected.deviceId != expectedId) throw DeviceChanged()
            val expected = if (release.assets.any { it.sha256 == connected.binarySha256 }) release
                else onlineReleaseFor(connected.deviceId) ?: release
            check(sessionId == id) { "设备连接已断开" }
            requireRuntimeAlignment(connected, expected)
            remoteAddress = address
            scheduleSession.value = id
            endpoint.value = connected
            return connected
        } catch (error: Throwable) {
            if (sessionId == id) closeNetwork()
            throw error
        } finally {
            if (opening === ready) opening = null
        }
    }

    suspend fun request(
        type: String,
        tool: String? = null,
        arguments: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
        text: String? = null,
        expectedSession: String? = sessionId,
        progress: (RuntimeProgress) -> Unit = {},
    ): RuntimeResponse {
        check(endpoint.value != null) { "请先连接设备" }
        check(expectedSession != null && sessionId == expectedSession) { "设备连接已改变" }
        val id = nextId()
        val request = RuntimeRequest(id, type, tool = tool, arguments = arguments, text = text, progress = type == "text")
        val response = CompletableDeferred<RuntimeResponse>()
        pending[id] = Pending(response, progress)
        return try {
            check(dispatch(id, "send", json.encodeToString(SessionRequest(expectedSession, json.encodeToString(request))))) { "发送失败" }
            withTimeout(if (type == "text") 175_000 else 35_000) { response.await() }
        } finally {
            pending.remove(id)
        }
    }

    suspend fun updateModel(session: String, type: String, arguments: JsonObject, configured: Boolean) {
        check(sessionId == session) { "设备连接已改变" }
        val response = request(type, arguments = arguments, expectedSession = session)
        check(response.ok) { response.error ?: "目标设备模型操作失败" }
        check(sessionId == session) { "设备连接已断开" }
        endpoint.value = checkNotNull(endpoint.value).copy(modelConfigured = configured)
    }

    suspend fun screenshot(): ByteArray {
        val target = connectedTarget()
        val artifact = json.decodeFromString<BinaryArtifact>(target.request("device.screenshot", JsonObject(emptyMap())))
        return downloadPng(target, artifact)
    }

    suspend fun appIcon(session: String, packageName: String, cacheKey: String?): ByteArray {
        val target = connectedTarget()
        check(target.session == session) { "设备连接已变化" }
        // Keep the permit until the server answers the descriptor request, even if its row disappears.
        val output = withContext(NonCancellable) {
            target.request("apps.icon", buildJsonObject { put("package", packageName) })
        }
        currentCoroutineContext().ensureActive()
        val fields = json.parseToJsonElement(output).jsonObject
        check(fields["package"]?.jsonPrimitive?.content == packageName) { "应用图标对象不匹配" }
        if (cacheKey != null) {
            check(fields["cacheKey"]?.jsonPrimitive?.content == cacheKey) { "应用已更新，请刷新应用列表" }
        }
        val artifact = json.decodeFromString<BinaryArtifact>(output)
        check(artifact.width == 96 && artifact.height == 96 && artifact.sizeBytes in 1..128 * 1024) {
            "应用图标尺寸无效"
        }
        return downloadPng(target, artifact)
    }

    suspend fun apkIcon(root: String, path: String): ByteArray {
        val target = connectedTarget()
        val output = target.request("apps.apk_icon", buildJsonObject {
            put("root", root)
            put("path", path)
        })
        val fields = json.parseToJsonElement(output).jsonObject
        check(fields["root"]?.jsonPrimitive?.content == root &&
            fields["filePath"]?.jsonPrimitive?.content == path) { "APK 图标对象不匹配" }
        val artifact = json.decodeFromString<BinaryArtifact>(output)
        check(artifact.width == 96 && artifact.height == 96 && artifact.sizeBytes in 1..128 * 1024) {
            "APK 图标尺寸无效"
        }
        return downloadPng(target, artifact)
    }

    private suspend fun downloadPng(target: ConnectedTarget, artifact: BinaryArtifact): ByteArray {
        artifact.requirePngDescriptor()
        target.checkCurrent()
        val id = nextId()
        val download = CompletableDeferred<String>()
        screenshots[id] = download
        try {
            check(dispatch(id, "screenshot", artifact.path)) { "无法下载截图" }
            val encoded = withTimeout(35_000) { download.await() }
            target.checkCurrent()
            check(encoded.length.toLong() == ((artifact.sizeBytes + 2) / 3) * 4) { "截图数据长度不匹配" }
            return Base64.decode(encoded).also(artifact::checkPng)
        } finally {
            screenshots.remove(id)
            dispatch(id, "screenshot-cancel", "")
        }
    }

    suspend fun exportScreenshot(png: ByteArray, share: Boolean): String {
        val id = nextId()
        val save = CompletableDeferred<String>()
        screenshotExports[id] = save
        try {
            val action = if (share) "screenshot-share" else "screenshot-save"
            check(dispatch(id, action, Base64.encode(png))) { if (share) "无法打开分享面板" else "无法打开保存窗口" }
            return save.await()
        } finally {
            screenshotExports.remove(id)
        }
    }

    fun close() {
        cancelReconnect()
        closeNetwork()
    }

    private fun closeNetwork() {
        dispatch("", "close", "")
        detachNetwork()
    }

    fun detach() {
        cancelReconnect()
        detachNetwork()
    }

    private fun detachNetwork() {
        scheduleSession.value = null
        endpoint.value = null
        sessionId = null
        remoteAddress = null
        val error = IllegalStateException("设备连接已断开")
        opening?.completeExceptionally(error)
        opening = null
        screenshots.values.forEach { it.completeExceptionally(error) }
        screenshots.clear()
        previews.values.forEach { it.finished.completeExceptionally(error) }
        previews.clear()
        val requests = pending.values.toList()
        pending.clear()
        requests.forEach { it.result.completeExceptionally(error) }
    }

    fun cancelReconnectFor(deviceId: String) {
        if (reconnectTargetState.value?.deviceId == deviceId) cancelReconnect()
    }

    fun cancelReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
        if (reconnectTargetState.value != null) notices.value = null
        reconnectTargetState.value = null
    }

    fun restoreLastDevice(device: RememberedDevice) {
        val host = device.host ?: return
        val port = device.runtimePort ?: return
        if (sessionId != null || endpoint.value != null) return
        reconnect("$host:$port", device.id, device.visibleName, immediate = true)
    }

    private suspend fun waitToReconnect(deviceId: String, pause: Int) {
        val backgroundGeneration = harmonyPageHideGeneration.value
        if (!harmonyPageActive.value) {
            harmonyPageActive.first { it }
            return
        }
        val previousEndpoints = discoveryEndpoints(deviceId, HarmonyDeviceDiscovery.state.value)
        notices.value = "连接不可用，${pause} 秒后重试"
        withTimeoutOrNull(pause * 1000L) {
            combine(harmonyPageActive, harmonyPageHideGeneration, HarmonyDeviceDiscovery.state) { active, generation, discovery ->
                active && (generation != backgroundGeneration ||
                    discoveryEndpoints(deviceId, discovery).any { it !in previousEndpoints })
            }.first { it }
        }
    }

    private fun discoveryEndpoints(deviceId: String, discovery: HarmonyDiscoveryState): Set<Pair<String, Int>> =
        discovery.services.filter { it.attributes["id"] == deviceId }
            .mapTo(mutableSetOf()) { it.host to it.port }

    private fun reconnect(address: String, deviceId: String, name: String?, immediate: Boolean = false) {
        if (reconnectJob?.isActive == true) return
        reconnectTargetState.value = ReconnectTarget(deviceId, name)
        reconnectJob = reconnectScope.launch {
            var attempt = 0
            var first = immediate
            while (true) {
                val pause = if (attempt == 3) 30 else 3
                if (!first) waitToReconnect(deviceId, pause)
                first = false
                harmonyPageActive.first { it }
                if (attempt == 3) attempt = 0
                attempt++
                notices.value = "正在重新连接设备…"
                val discovery = HarmonyDeviceDiscovery.state.value
                val advertised = discovery.services.filter { it.attributes["id"] == deviceId }
                    .associateBy { "${it.host}:${it.port}" }
                val candidates = if (address in advertised) {
                    listOf(address) + (advertised.keys - address)
                } else {
                    advertised.keys + address
                }
                var rejection: IllegalStateException? = null
                for (targetAddress in candidates) {
                    harmonyPageActive.first { it }
                    try {
                        open(targetAddress, deviceId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (error is RuntimeAlignmentRequired || (error is DeviceChanged && rejection == null)) {
                            rejection = error
                        }
                        continue
                    }
                    advertised[targetAddress]?.let { service ->
                        val saved = HarmonyDeviceHistory.state.value.firstOrNull { it.id == deviceId }
                        val adbPort = if (saved?.method == ConnectionMethod.TCP) {
                            discovery.adb.firstOrNull { !it.wireless && it.host == service.host }?.port
                        } else {
                            saved?.wirelessGuid?.let { discovery.wirelessPort(service.host, it) }
                        }
                        HarmonyDeviceHistory.updateAddress(deviceId, service.host, service.port, adbPort)
                    }
                    notices.value = null
                    reconnectTargetState.value = null
                    reconnectJob = null
                    return@launch
                }
                if (rejection != null) {
                    notices.value = rejection.message
                    reconnectTargetState.value = null
                    reconnectJob = null
                    return@launch
                }
            }
        }
    }

    fun receive(id: String, kind: String, value: String) {
        if (kind.startsWith("file-")) {
            HarmonyFileDownloads.receive(id, kind, value)
            return
        }
        if (kind.startsWith("preview-")) {
            val preview = previews[id] ?: return
            if (preview.finished.isCompleted) return
            try {
                when (kind) {
                    "preview-chunk" -> {
                        check(value.length <= 43_692) { "预览数据块超出限制" }
                        preview.framing.accept(Base64.decode(value))
                    }
                    "preview-end" -> {
                        preview.framing.finish()
                        preview.finished.complete(Unit)
                    }
                    "preview-error" -> error(value)
                }
            } catch (error: Exception) {
                preview.finished.completeExceptionally(error)
            }
            return
        }
        if (kind == "screenshot-export-result" || kind == "screenshot-export-error") {
            screenshotExports[id]?.let {
                if (kind == "screenshot-export-result") it.complete(value)
                else it.completeExceptionally(IllegalStateException(value))
            }
            return
        }
        if (kind == "screenshot-result" || kind == "screenshot-error") {
            screenshots[id]?.let {
                if (kind == "screenshot-result") it.complete(value)
                else it.completeExceptionally(IllegalStateException(value))
            }
            return
        }
        if (kind == "error" && id != sessionId) {
            pending.remove(id)?.result?.completeExceptionally(IllegalStateException(value))
            return
        }
        if (id != sessionId) return
        when (kind) {
            "connected" -> {
                val remote = runCatching { json.decodeFromString<RuntimeStatus>(value) }.getOrNull()
                if (remote != null && remote.protocol == PROTOCOL_VERSION && remote.deviceId.isNotBlank()) {
                    opening?.complete(remote)
                } else {
                    opening?.completeExceptionally(IllegalStateException("设备协议不匹配"))
                }
            }
            "message" -> receiveMessage(value)
            "error" -> opening?.completeExceptionally(IllegalStateException(value))
            "lost" -> {
                val address = remoteAddress
                val device = endpoint.value
                notices.value = value
                detachNetwork()
                val saved = HarmonyDeviceHistory.state.value.firstOrNull { it.id == device?.deviceId }
                if (address != null && saved != null) reconnect(address, saved.id, saved.visibleName)
            }
        }
    }

    private fun receiveMessage(value: String) {
        val message = runCatching { json.parseToJsonElement(value).jsonObject }.getOrNull() ?: return
        val id = runCatching { message["id"]?.jsonPrimitive?.contentOrNull }.getOrNull() ?: return
        val protocol = runCatching { message["protocol"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() }.getOrNull()
        if (protocol != PROTOCOL_VERSION) return
        val receiver = pending[id] ?: return
        if (message["type"]?.toString() == "\"assistant.state\"") {
            runCatching { json.decodeFromJsonElement(RuntimeProgress.serializer(), message) }.getOrNull()
                ?.let(receiver.progress)
        } else {
            runCatching { json.decodeFromJsonElement(RuntimeResponse.serializer(), message) }.getOrNull()
                ?.let { pending.remove(id); receiver.result.complete(it) }
        }
    }

    internal fun nextId(): String = "hos-${++sequence}"
}
