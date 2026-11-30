package ernest.airc.harmony

import kotlin.io.encoding.Base64
import ernest.airc.RuntimeAsset
import ernest.airc.RuntimeDeployment
import ernest.airc.RuntimePrivilege
import ernest.airc.RuntimeRelease
import ernest.airc.TvImeProtocol
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val DIRECTORY = "/data/local/tmp/airc"
private const val BINARY = "$DIRECTORY/airc-runtime"
private const val VERSION_CODE = 4

internal object HarmonyAdb {
    enum class ServiceAction { QUERY, INSTALL, RESTART, STOP }
    data class InstalledRuntime(val port: Int, val message: String)
    @Serializable
    private data class ManagedServiceStatus(
        val running: Boolean,
        val ready: Boolean = false,
        val port: Int? = null,
        val deviceId: String? = null,
    )
    private data class Pending(val reply: CompletableDeferred<String>, val report: (String) -> Unit)
    private val pending = mutableMapOf<String, Pending>()
    private var sequence = 0L
    private val adbLock = Mutex()
    private val connected = MutableStateFlow(false)
    val isConnected = connected.asStateFlow()
    private val pairingBitmap = MutableStateFlow<ByteArray?>(null)
    val pairingQr = pairingBitmap.asStateFlow()
    private val rootPreference = MutableStateFlow<Boolean?>(null)
    val preferRoot = rootPreference.asStateFlow()
    private var rootPreferenceSave: Pair<String, CompletableDeferred<Unit>>? = null

    fun loadRootPreference(value: String) {
        rootPreference.value = value.toBooleanStrictOrNull()
    }

    suspend fun setRootPreference(value: Boolean) {
        check(rootPreferenceSave == null) { "正在保存运行权限设置" }
        val id = HarmonyTransport.nextId()
        val saved = CompletableDeferred<Unit>()
        rootPreferenceSave = id to saved
        try {
            check(dispatch(id, "prefer-root-save", value.toString())) { "无法打开设置存储" }
            check(withTimeoutOrNull(10_000) { saved.await(); true } == true) { "等待保存确认超时，请重新打开应用核对设置" }
            rootPreference.value = value
        } finally {
            rootPreferenceSave = null
        }
    }

    fun receiveRootPreferenceSave(id: String, success: Boolean) {
        val (requestId, saved) = rootPreferenceSave ?: return
        if (requestId != id) return
        if (success) saved.complete(Unit)
        else saved.completeExceptionally(IllegalStateException("无法保存运行权限设置"))
    }
    private val json = Json { ignoreUnknownKeys = true }

    fun receive(id: String, kind: String, data: String) {
        val request = pending[id] ?: return
        when (kind) {
            "adb-progress" -> request.report(data)
            "adb-qr-image" -> runCatching { Base64.decode(data) }
                .onSuccess { pairingBitmap.value = it }
                .onFailure { request.reply.completeExceptionally(IllegalStateException("无法读取无线配对二维码")) }
            "adb-qr-hidden" -> pairingBitmap.value = null
            "adb-result" -> request.reply.complete(data)
            "adb-cancelled" -> request.reply.cancel()
            "adb-error" -> request.reply.completeExceptionally(IllegalStateException(data))
        }
    }

    fun detach() {
        connected.value = false
        pairingBitmap.value = null
        rootPreferenceSave?.second?.completeExceptionally(IllegalStateException("设置存储已关闭"))
        val requests = pending.values.toList()
        pending.clear()
        requests.forEach { it.reply.completeExceptionally(IllegalStateException("ADB 已断开")) }
    }

    suspend fun inspect(host: String, adbPort: Int, report: (String) -> Unit): String =
        session(host, adbPort, report) {
            val model = shell("getprop ro.product.model").trim()
            val sdk = shell("getprop ro.build.version.sdk").trim().toIntOrNull()
            val abis = shell("getprop ro.product.cpu.abilist").trim()
            check(sdk != null && abis.isNotBlank()) { "无法读取目标 Android 版本或 ABI" }
            "ADB 已连接 · $model · API $sdk · $abis"
        }

    suspend fun install(
        host: String, adbPort: Int?, runtimePort: Int, report: (String) -> Unit, wireless: Boolean = false,
        expectedDeviceId: String? = null, restart: Boolean = false, wirelessGuid: String? = null,
        onConnectedPort: (Int) -> Unit = {},
        beforeChange: () -> Unit = {},
        fallbackTcpPorts: List<Int> = emptyList(),
        onlineRelease: RuntimeRelease? = null,
    ): InstalledRuntime = session(host, adbPort, report, wireless = wireless, wirelessGuid = wirelessGuid,
        fallbackTcpPorts = fallbackTcpPorts) { port ->
        onConnectedPort(port)
        installConnected(runtimePort, report, expectedDeviceId, restart = restart, beforeChange = beforeChange,
            onlineRelease = onlineRelease)
    }

    suspend fun bundledRelease(): RuntimeRelease =
        json.decodeFromString<RuntimeRelease>(call("adb-manifest")).also { it.validate(VERSION_CODE) }

    suspend fun manageService(
        host: String, adbPort: Int?, runtimePort: Int, wireless: Boolean, expectedDeviceId: String,
        action: ServiceAction, report: (String) -> Unit, beforeChange: () -> Unit,
        wirelessGuid: String? = null,
        onlineRelease: RuntimeRelease? = null,
        onRunningPort: (Int) -> Unit = {},
        requestedRoot: Boolean? = null,
    ): String = session(host, adbPort, report, wireless = wireless, wirelessGuid = wirelessGuid) { port ->
        val output = if (action == ServiceAction.RESTART || action == ServiceAction.INSTALL) {
            installConnected(runtimePort, report, expectedDeviceId,
                restart = action == ServiceAction.RESTART, beforeChange = beforeChange, onlineRelease = onlineRelease,
                requestedRoot = requestedRoot)
                .also { onRunningPort(it.port) }.message
        } else {
            val privilege = deploymentAccess(expectedDeviceId)
            if (action == ServiceAction.STOP) beforeChange()
            val command = if (action == ServiceAction.STOP) "stop" else "status"
            val result = shell(privilege.command("$BINARY service $command --state-dir $DIRECTORY/state"))
            val status = runCatching { json.decodeFromString<ManagedServiceStatus>(result.trim()) }
                .getOrElse { error("无法读取目标服务状态：${result.trim().take(240)}") }
            when {
                action == ServiceAction.STOP -> {
                    check(!status.running) { "目标服务仍在运行" }
                    "目标服务已停止"
                }
                !status.running -> "目标服务未运行"
                else -> {
                    val activePort = status.port?.takeIf { it in 1..65535 }
                    check(activePort != null && status.deviceId == expectedDeviceId) { "运行中的服务身份或端口不匹配" }
                    if (status.ready) "目标服务正在运行 · 端口 $activePort"
                    else "目标服务尚未就绪 · 端口 $activePort"
                }
            }
        }
        if (wireless) HarmonyDeviceHistory.updateWirelessPort(expectedDeviceId, host, port)
        output
    }

    @kotlinx.serialization.Serializable
    data class PairedTarget(val host: String, val port: Int, val guid: String)

    suspend fun pairAndInstall(
        host: String, pairingPort: Int?, connectionPort: Int?, code: String?, runtimePort: Int,
        beforeChange: () -> Unit,
        report: (String) -> Unit,
    ): Pair<PairedTarget, InstalledRuntime> = adbLock.withLock {
        try {
            val target = call(if (code == null) "adb-wireless-qr" else "adb-wireless-code", buildJsonObject {
                put("host", host)
                pairingPort?.let { put("pairPort", it) }
                connectionPort?.let { put("connectionPort", it) }
                code?.let { put("code", it) }
            }.toString(), report)
            connected.value = true
            json.decodeFromString<PairedTarget>(target) to installConnected(runtimePort, report, beforeChange = beforeChange)
        } finally {
            dispatch("", "adb-close", "")
            connected.value = false
        }
    }

    private suspend fun deploymentAccess(expectedDeviceId: String?, preferRoot: Boolean? = null): RuntimePrivilege {
        val privilege = RuntimePrivilege.detectForDeployment(DIRECTORY, rootPreference.value == true, preferRoot, ::shell)
        suspend fun managed(command: String) = shell(privilege.command(command))

        check(managed(
            "if [ ! -L $DIRECTORY ] && [ ! -L $DIRECTORY/state ] && [ ! -L $BINARY ] && [ ! -L $BINARY.next ]; then echo airc-safe; fi",
        ).trim() == "airc-safe") { "部署路径不能是符号链接" }
        if (expectedDeviceId != null) {
            val id = managed("if [ -f $DIRECTORY/state/device-id ] && [ ! -L $DIRECTORY/state/device-id ]; then cat $DIRECTORY/state/device-id; fi").trim()
            check(id == expectedDeviceId) { "无法通过 ADB 核对已保存的设备，请重新扫描或手动部署" }
        }
        return privilege
    }

    private suspend fun installConnected(
        runtimePort: Int, report: (String) -> Unit, expectedDeviceId: String? = null,
        restart: Boolean = false, beforeChange: () -> Unit = {},
        onlineRelease: RuntimeRelease? = null,
        requestedRoot: Boolean? = null,
    ): InstalledRuntime {
        val release = onlineRelease ?: bundledRelease()
        val sdk = shell("getprop ro.build.version.sdk").trim().toIntOrNull()
        check(sdk != null && sdk >= 24) { "被控端需要 Android 7.0 / API 24 或更高版本" }
        val asset = release.selectAsset(shell("getprop ro.product.cpu.abilist").trim().split(','))
        val privilege = deploymentAccess(expectedDeviceId, requestedRoot)
        suspend fun managed(command: String) = shell(privilege.command(command))
        val aligned = asset.sha256 == managed("sha256sum $BINARY 2>/dev/null").trim().substringBefore(' ')
        val existingRoot = managed("if [ -e $DIRECTORY/.root-mode ]; then echo root; fi").trim() == "root"
        if (aligned && !restart && existingRoot == privilege.useRoot) {
            report("配套程序已安装，检查服务")
            beforeChange()
            val start = shell(privilege.launch("$BINARY service start --state-dir $DIRECTORY/state --port $runtimePort"))
            val status = start.lineSequence().map(String::trim).firstOrNull { it.startsWith("{") }
                ?.let { runCatching { json.decodeFromString<ManagedServiceStatus>(it) }.getOrNull() }
            val activePort = status?.port?.takeIf { it in 1..65535 }
            check(status?.running == true && activePort != null) { "无法确认已启动服务的端口：${start.trim().take(240)}" }
            return InstalledRuntime(activePort, "设备端 ${release.version} 已启动")
        }

        val ownership = if (privilege.manager != RuntimePrivilege.Mode.SHELL) "chown -h 2000:2000 $DIRECTORY && " else ""
        check(managed("mkdir -p $DIRECTORY && chmod 700 $DIRECTORY && ${ownership}rm -f $BINARY.next && echo airc-ready")
            .trim() == "airc-ready") { "无法准备部署目录" }
        val scriptPath = "$DIRECTORY/deploy-hos-${Random.nextLong().toULong().toString(16)}.sh"
        val quoted = RuntimePrivilege.quote(scriptPath)
        try {
            if (aligned) {
                report("正在准备重启配套服务")
                check(managed("cp -p $BINARY $BINARY.next && echo airc-staged").trim() == "airc-staged") { "无法准备服务重启" }
            } else {
                report("正在校验并推送设备端 ${release.version} · ${asset.abi}")
                pushAsset("$BINARY.next", asset, report)
            }
            check(managed("sha256sum $BINARY.next").trim().substringBefore(' ') == asset.sha256) {
                "目标二进制摘要校验失败"
            }
            check(managed("$BINARY.next --version").lineSequence().any { it.trim() == release.version }) {
                "目标程序无法运行或版本不一致"
            }
            val script = RuntimeDeployment.script(DIRECTORY, runtimePort, privilege)
            call("adb-push", buildJsonObject {
                put("path", scriptPath)
                put("text", script)
            }.toString())
            check(managed("cat $quoted").replace("\r\n", "\n").trimEnd('\n') == script.trimEnd('\n')) {
                "目标部署脚本校验失败"
            }
            report("正在启动服务，失败时恢复原版本")
            beforeChange()
            val result = withContext(NonCancellable) { managed("sh $quoted") }
            check(result.lineSequence().any { it.trim() == "airc-committed" }) { "部署未提交：$result" }
            return InstalledRuntime(runtimePort, "设备端 ${release.version} 已启动")
        } finally {
            withContext(NonCancellable) {
                runCatching { managed("rm -f $quoted $BINARY.next") }
            }
        }
        }

    private suspend fun <T> session(
        host: String, port: Int?, report: (String) -> Unit,
        wireless: Boolean = false, wirelessGuid: String? = null,
        beforeConnect: () -> Unit = {}, fallbackTcpPorts: List<Int> = emptyList(),
        reportConnection: Boolean = true, action: suspend (Int) -> T,
    ): T = adbLock.withLock {
        beforeConnect()
        try {
            val candidates = if (wireless) listOf(port) else (listOf(port) + fallbackTcpPorts).distinct()
            val connectedPort = connectAdb(host, candidates, wireless, wirelessGuid, report)
            if (reportConnection) connected.value = true
            action(connectedPort)
        } finally {
            dispatch("", "adb-close", "")
            if (reportConnection) connected.value = false
        }
    }

    private suspend fun connectAdb(
        host: String, candidates: List<Int?>, wireless: Boolean, wirelessGuid: String?, report: (String) -> Unit,
    ): Int {
        for ((index, candidate) in candidates.withIndex()) {
            report(if (wireless) "正在连接无线 ADB" else "正在连接 ADB · ${candidate ?: "未知端口"}")
            try {
                return call("adb-connect", buildJsonObject {
                    put("host", host)
                    candidate?.let { put("port", it) }
                    put("wireless", wireless)
                    wirelessGuid?.let { put("guid", it) }
                }.toString(), report).toIntOrNull()?.takeIf { it in 1..65535 } ?: error("无法确认 ADB 连接端口")
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if ((error is CancellationException && error !is TimeoutCancellationException) ||
                    index == candidates.lastIndex) throw error
                call("adb-close")
            }
        }
        error("未配置 ADB 连接端口")
    }

    suspend fun <T> withTvIme(
        host: String, port: Int?, wireless: Boolean, wirelessGuid: String?, checkTarget: () -> Unit,
        reportConnection: Boolean = true,
        action: suspend (TvImeProtocol) -> T,
    ): T = session(host, port, {}, wireless = wireless, wirelessGuid = wirelessGuid, beforeConnect = checkTarget,
        reportConnection = reportConnection) {
        checkTarget()
        val asset = json.decodeFromString<RuntimeAsset>(call("adb-ime-info"))
        check(asset.file == "airc-input-method.apk" && asset.size > 0 && asset.sha256.matches(Regex("[a-f0-9]{64}"))) {
            "配套输入法 APK 信息无效"
        }
        action(TvImeProtocol(::shell, { destination -> pushAsset(destination, asset) }, { asset.sha256 }, checkTarget))
    }

    private suspend fun shell(command: String): String = call("adb-shell", command)

    private suspend fun pushAsset(destination: String, asset: RuntimeAsset, report: (String) -> Unit = {}) {
        call("adb-push", buildJsonObject {
            put("path", destination)
            put("asset", asset.file)
            put("size", asset.size)
            put("digest", asset.sha256)
            asset.url?.let { put("url", it) }
        }.toString(), report)
    }

    private suspend fun call(kind: String, data: String = "", report: (String) -> Unit = {}): String {
        val id = "adb-${++sequence}"
        val response = CompletableDeferred<String>()
        pending[id] = Pending(response, report)
        return try {
            check(dispatch(id, kind, data)) { "无法调用鸿蒙 ADB 适配器" }
            withTimeout(if (kind == "adb-push" || kind == "adb-wireless-qr") 240_000 else 95_000) { response.await() }
        } finally {
            pending.remove(id)
            if (kind == "adb-wireless-qr") pairingBitmap.value = null
        }
    }
}
