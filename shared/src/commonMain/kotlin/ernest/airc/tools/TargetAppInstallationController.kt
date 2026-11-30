package ernest.airc

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

interface AppInstallationTarget : FileBrowserTarget {
    suspend fun approveInstall(arguments: JsonObject): String
}

open class TargetAppInstallationController(
    private val scope: CoroutineScope,
    private val capture: () -> AppInstallationTarget,
) {
    private val mutable = MutableStateFlow(AppInstallationState())
    val state = mutable.asStateFlow()
    private val json = Json { ignoreUnknownKeys = true }
    private var generation = 0L
    private var job: Job? = null
    private var approval: CompletableDeferred<Boolean>? = null
    fun confirm(accepted: Boolean) { approval?.complete(accepted) }
    fun dismissPending() {
        val pending = approval
        if (pending != null) pending.complete(false)
        else if (state.value.busy) cancel()
    }
    fun cancel() { if (state.value.phase !in listOf("committing", "verifying")) job?.cancel() }
    fun clear() { generation++; job?.cancel(); mutable.value = AppInstallationState() }
    fun add(apk: TargetApkInfo) {
        if(state.value.busy) return
        val selected = state.value.selectedApks
        val error = when {
            selected.any { it.root == apk.root && it.path == apk.path } -> "此 APK 已加入"
            selected.size >= 32 -> "最多选择 32 个 APK"
            selected.any { it.root != apk.root } -> "多包必须位于同一文件范围"
            else -> null
        }
        mutable.update { if(error != null) it.copy(error=error) else it.copy(selectedApks=selected+apk,error=null) }
    }
    fun remove(apk: TargetApkInfo) { if(!state.value.busy) mutable.update { it.copy(selectedApks=it.selectedApks.filterNot { entry -> entry.root==apk.root && entry.path==apk.path },error=null) } }
    fun prepare(apk: TargetApkInfo, update: Boolean, available: Boolean) = prepareApks(listOf(apk), update, available)
    fun prepareSelected(update: Boolean, available: Boolean) = prepareApks(state.value.selectedApks,update,available)
    protected fun prepareCatalogApk(apk: TargetApkInfo, update: Boolean, target: () -> AppInstallationTarget) =
        prepareApks(listOf(apk), update, true, target, launchAfter = true)

    private fun prepareApks(apks: List<TargetApkInfo>, update: Boolean, available: Boolean,
        captureTarget: () -> AppInstallationTarget = capture, launchAfter: Boolean = false) = run(available, captureTarget) { token, target ->
        target.checkCurrent()
        validateApkSet(apks)
        val apk = apks.first()
        var taskId: String? = null
        var finished = false
        var prepared: AppInstallProposal? = null
        try {
            var task = json.decodeFromString<TransferProgress>(target.request("apps.install", buildJsonObject {
                put("root", apk.root); put("update", update)
                if(apks.size == 1) { put("path",apk.path); put("sha256",apk.sha256) }
                else putJsonArray("apks") { apks.forEach { entry -> add(buildJsonObject { put("path",entry.path); put("sha256",entry.sha256) }) } }
            }))
            taskId = task.id
            while (true) {
                target.checkCurrent()
                check(task.id == taskId && task.direction == "apk_prepare" && task.root == apk.root && task.name == apk.path) { "APK 准备对象不匹配" }
                if (token == generation) mutable.update { it.copy(phase = task.phase, bytes = task.bytesTransferred, total = task.sizeBytes) }
                if (task.phase in listOf("completed", "failed", "cancelled")) break
                delay(300); task = json.decodeFromString(target.request("task.progress", buildJsonObject { put("id", taskId) }))
            }
            check(task.phase == "completed") { task.error ?: "APK 准备未完成" }
            prepared = json.decodeFromJsonElement<AppInstallProposal>(checkNotNull(task.result))
            val proposed = prepared.apks.ifEmpty { listOf(prepared.apk) }
            check(proposed.toSet() == apks.toSet() && prepared.update == update) { "APK 确认内容与所选文件不匹配" }
            executeProposal(prepared, token, target)
            if (launchAfter && state.value.phase == "completed") {
                target.checkCurrent()
                try {
                    target.request("apps.open", buildJsonObject { put("package", apk.packageName) })
                    target.checkCurrent()
                    if (token == generation) mutable.update { it.copy(message = "安装完成，已发送启动请求：${apk.packageName}") }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { if (token == generation) mutable.update { it.copy(error = "安装已完成，但启动失败：${e.message}") } }
            }
            finished = true
        } finally {
            if (!finished) withContext(NonCancellable) { withTimeoutOrNull(5000) { runCatching {
                target.checkCurrent()
                prepared?.let { target.approveInstall(buildJsonObject { put("id", it.id); put("accepted", false) }) }
                if (prepared == null && taskId != null) target.request("task.cancel", buildJsonObject { put("id", taskId) })
            } } }
        }
    }
    fun pending(available: Boolean) = run(available) { token, target ->
        val proposals = json.decodeFromString<List<AppInstallProposal>>(target.request("apps.install_pending", JsonObject(emptyMap())))
        executeProposal(proposals.firstOrNull() ?: error("没有待确认的 APK 安装"), token, target)
    }
    @OptIn(kotlin.uuid.ExperimentalUuidApi::class)
    private fun run(available: Boolean, captureTarget: () -> AppInstallationTarget = capture, operation: suspend (Long, AppInstallationTarget) -> Unit) {
        if (!available || state.value.busy) return
        val token = generation
        mutable.update { it.copy(noticeId = kotlin.uuid.Uuid.random().toString(), busy = true, phase = "preparing", error=null, message=null) }
        job = scope.launch {
            try { operation(token, captureTarget()) }
            catch (e: CancellationException) { if (token == generation) mutable.update { it.copy(phase = "cancelled") }; throw e }
            catch (e: Exception) { if (token == generation) mutable.update { it.copy(phase = "failed", error = e.message ?: "安装操作失败") } }
            finally { if (token == generation) mutable.update { it.copy(busy = false, proposal = null) } }
        }
    }
    private suspend fun confirmInstalled(proposal: AppInstallProposal, requireChange: Boolean, token: Long, target: AppInstallationTarget) {
        if (token == generation) mutable.update { it.copy(phase = "verifying") }
        var failure = "未能确认被控设备上的安装状态"
        repeat(3) { attempt ->
            target.checkCurrent()
            try {
                val info = json.decodeFromString<TargetAppInfo>((withTimeoutOrNull(5_000) { target.request("apps.info", buildJsonObject { put("package", proposal.apk.packageName) }) } ?: error("查询超时")))
                target.checkCurrent()
                val matches = info.packageName == proposal.apk.packageName && info.userId == proposal.userId && info.versionCode == proposal.apk.versionCode
                val previous = proposal.currentApp
                val changed = previous == null || previous.versionCode != info.versionCode || previous.codePath != info.codePath || previous.lastUpdateTime != info.lastUpdateTime
                if (matches && (!requireChange || changed)) return
                failure = if (matches) "自动查询发现仍为安装前的相同版本，无法确认本次安装完成"
                    else "自动查询的安装状态不匹配：${info.packageName}，版本 ${info.versionCode}，用户 ${info.userId}"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                target.checkCurrent()
                failure = "自动查询最终安装状态失败：${e.message ?: "设备未返回应用信息"}"
            }
            if (attempt < 2) delay(500)
        }
        error(failure)
    }
    private suspend fun executeProposal(proposal: AppInstallProposal, token: Long, target: AppInstallationTarget) {
        check(proposal.kind == "app_install" && proposal.approvalRequired && (proposal.currentApp == null || proposal.update)) { "安装提案无效" }
        val apks = proposal.apks.ifEmpty { listOf(proposal.apk) }
        validateApkSet(apks)
        check(apks.single { it.split.isNullOrEmpty() } == proposal.apk) { "base APK 确认内容不匹配" }
        val pending = CompletableDeferred<Boolean>(); approval = pending
        var submitted = false
        try {
            target.checkCurrent()
            if (token == generation) mutable.update { it.copy(proposal = proposal, phase = "awaiting_approval") }
            if (!pending.await()) { if (token == generation) mutable.update { it.copy(phase = "cancelled") }; return }
            target.checkCurrent(); submitted = true
            var task = json.decodeFromString<TransferProgress>(target.approveInstall(buildJsonObject { put("id", proposal.id) }))
            if (token == generation) mutable.update { it.copy(proposal = null, phase = "committing") }
            val id = task.id
            while (true) {
                check(task.id == id && task.direction == "app_install" && task.root == "apps" && task.name == proposal.apk.packageName && task.unit == "bytes") { "安装任务对象不匹配" }
                if(task.phase in listOf("completed", "failed", "cancelled")) break
                delay(300); target.checkCurrent()
                task = json.decodeFromString(target.request("task.progress", buildJsonObject { put("id", id) }))
            }
            if (task.phase == "completed") {
            val result = checkNotNull(task.result).jsonObject
            check(result["installed"]?.jsonPrimitive?.boolean == true && result["package"]?.jsonPrimitive?.content == proposal.apk.packageName && result["versionCode"]?.jsonPrimitive?.long == proposal.apk.versionCode && result["userId"]?.jsonPrimitive?.int == proposal.userId && result["sha256"]?.jsonPrimitive?.content == proposal.apk.sha256) { "安装结果对象不匹配，请查询应用信息" }
            if(apks.size > 1) {
                val installedApks = json.decodeFromJsonElement<List<TargetApkInfo>>(checkNotNull(result["apks"]))
                check(installedApks.toSet() == apks.toSet()) { "多包安装结果不匹配，请查询应用信息" }
            }
            }
            confirmInstalled(proposal, task.phase != "completed", token, target)
            if (token == generation) mutable.update { it.copy(phase = "completed", message = "安装完成：${proposal.apk.packageName}（版本 ${proposal.apk.versionCode}，用户 ${proposal.userId}）") }
        } finally {
            if (approval === pending) approval = null
            if (!submitted) withContext(NonCancellable) { withTimeoutOrNull(5000) { runCatching {
                target.checkCurrent(); target.approveInstall(buildJsonObject { put("id", proposal.id); put("accepted", false) })
            } } }
        }
    }
}
