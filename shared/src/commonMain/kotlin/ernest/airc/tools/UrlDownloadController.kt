package ernest.airc

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
/** A validated address; a blank name delegates naming to the target. */
data class DownloadAddress(val suggestedName: String = "")

class UrlDownloadController(
    private val scope: CoroutineScope,
    private val parseAddress: (String) -> DownloadAddress?,
    private val captureTarget: (() -> FileActionTarget)?,
    private val approve: (suspend (JsonObject) -> String)? = null,
    private val request: suspend (String, JsonObject) -> String,
) {
    fun validUrl(value: String): Boolean = parseAddress(value) != null

    private val mutable = MutableStateFlow(UrlDownloadState())
    val state = mutable.asStateFlow()
    private val json = Json { ignoreUnknownKeys = true }
    private var generation = 0L
    private var job: Job? = null
    private var infoJob: Job? = null
    private var infoGeneration = 0L
    private var manualName = false
    private var overwriteApproval: CompletableDeferred<Boolean>? = null
    fun confirmOverwrite(accepted: Boolean) { overwriteApproval?.complete(accepted) }
    fun dismissConflict() { if (!state.value.busy) mutable.update { it.copy(conflict = null, phase = "idle") } }
    fun renameConflict(name: String, available: Boolean) {
        if (!available || state.value.busy || state.value.conflict == null || !validTargetFileName(name.trim())) return
        editName(name.trim()); start(available)
    }
    fun editUrl(value: String) {
        if (state.value.busy || value == state.value.url) return
        infoGeneration++; infoJob?.cancel()
        val inferred = parseAddress(value)?.suggestedName.orEmpty()
        mutable.update { it.copy(url = value, name = if (manualName) it.name else inferred,
            infoReady = false, infoLoading = false, fileSize = null, infoError = null, phase = "idle", bytes = 0, total = null, destination = null, error = null, noticeId = null, conflict = null) }
    }
    fun editName(value: String) { if(!state.value.busy) { manualName = true; mutable.update { it.copy(name = value, conflict = null) } } }
    fun inspect(available: Boolean) {
        infoJob?.cancel()
        val token = ++infoGeneration
        val url = state.value.url.trim()
        if (!available || state.value.busy || !validUrl(url)) { mutable.update { it.copy(infoLoading = false) }; return }
        val target = try {
            captureTarget?.invoke()
        } catch (_: Exception) {
            mutable.update { it.copy(infoLoading = false, infoError = "设备连接已改变，请重新查询") }
            return
        }
        mutable.update { it.copy(infoLoading = true, infoReady = false, fileSize = null, infoError = null) }
        infoJob = scope.launch {
            try {
                delay(400)
                target?.checkCurrent()
                val args = buildJsonObject { put("url", url) }
                val output = withTimeout(12000) { if (captureTarget != null) checkNotNull(target).request("files.url_info", args) else request("files.url_info", args) }
                val info = json.decodeFromString<UrlFileInfo>(output)
                check(validTargetFileName(info.name) && (info.sizeBytes?.let { it >= 0 } != false)) { "网址文件信息无效" }
                if (captureTarget != null) checkNotNull(target).checkCurrent()
                if (token == infoGeneration) mutable.update { it.copy(name = if (manualName) it.name else info.name,
                    fileSize = info.sizeBytes, infoReady = true, infoLoading = false) }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (token == infoGeneration) mutable.update { it.copy(infoLoading = false, infoError = "暂时无法获取文件信息，仍可尝试下载。") }
            }
        }
    }
    fun directory(root: String, path: String) {
        if(!state.value.busy && root in listOf("downloads", "inbox", "full") && (path.isEmpty() || path.split('/').all(::validTargetFileName)))
            mutable.update { it.copy(root = root, directory = path, conflict = null) }
    }
    fun clear(keepUnsubmittedDraft: Boolean = false) {
        val previous = state.value
        val preserve = keepUnsubmittedDraft && !previous.busy && previous.noticeId == null && previous.url.isNotBlank()
        generation++
        job?.cancel()
        infoGeneration++
        infoJob?.cancel()
        manualName = preserve && manualName
        mutable.value = if (preserve) {
            val name = if (manualName) previous.name else parseAddress(previous.url)?.suggestedName.orEmpty()
            UrlDownloadState(url = previous.url, name = name)
        } else UrlDownloadState()
    }
    fun cancel() { job?.cancel() }
    @OptIn(kotlin.uuid.ExperimentalUuidApi::class)
    fun start(available: Boolean, overwrite: Boolean = false) {
        val draft = state.value
        if (overwrite && draft.conflict?.canOverwrite != true) return
        if(!available || draft.busy || !validUrl(draft.url) || (draft.name.isNotBlank() && !validTargetFileName(draft.name.trim()))) return
        val target = try {
            captureTarget?.invoke()
        } catch (error: Exception) {
            mutable.update { it.copy(phase = "failed", error = error.message ?: "请先连接设备") }
            return
        }
        infoGeneration++; infoJob?.cancel()
        val token = generation
        mutable.value = draft.copy(noticeId = kotlin.uuid.Uuid.random().toString(), busy = true, infoLoading = false, phase = "connecting", bytes = 0, total = null, destination = null, error = null, conflict = null, overwriteProposal = null)
        job = scope.launch {
            var id: String? = null; var terminal = false; var userCancelled = false; var downloadRequested = false
            fun checkTarget() { check(token == generation) { "目标连接已改变" }; if(captureTarget != null) checkNotNull(target).checkCurrent() }
            suspend fun query(tool: String, args: JsonObject): String = if(captureTarget != null) checkNotNull(target).request(tool, args) else request(tool, args)
            try {
                checkTarget()
                var overwriteToken: String? = null
                if (overwrite) {
                    val path = listOf(draft.directory, draft.name.trim()).filter { it.isNotEmpty() }.joinToString("/")
                    val proposal = json.decodeFromString<FileActionProposal>(query("files.prepare_overwrite", buildJsonObject { put("root", draft.root); put("path", path) }))
                    check(proposal.kind == "overwrite" && proposal.root == draft.root && proposal.path == path && proposal.approvalRequired && !proposal.directory && !proposal.symlink) { "覆盖确认信息不匹配" }
                    checkTarget()
                    val pending = CompletableDeferred<Boolean>(); overwriteApproval = pending
                    var approved = false
                    suspend fun approval(accepted: Boolean): String {
                        checkTarget()
                        val args = buildJsonObject { put("id", proposal.id); if (!accepted) put("accepted", false) }
                        return if (captureTarget != null) checkNotNull(target).approveFile(args) else checkNotNull(approve) { "覆盖确认接口不可用" }(args)
                    }
                    try {
                        mutable.update { it.copy(phase = "awaiting_approval", overwriteProposal = proposal) }
                        if (!pending.await()) { approval(false); approved = true; terminal = true; mutable.update { it.copy(phase = "cancelled") }; return@launch }
                        overwriteToken = json.parseToJsonElement(approval(true)).jsonObject.getValue("id").jsonPrimitive.content
                        approved = true
                    } finally {
                        if (!approved) withContext(NonCancellable) { withTimeoutOrNull(5000) { runCatching { approval(false) } } }
                        if (overwriteApproval === pending) overwriteApproval = null
                        if (token == generation) mutable.update { it.copy(overwriteProposal = null) }
                    }
                }
                fun acceptConflict(value: JsonElement): Boolean {
                    val conflict = json.decodeFromJsonElement<DownloadNameConflict>(value)
                    check(conflict.root == draft.root && validTargetFileName(conflict.name) && validTargetFileName(conflict.suggestedName) && conflict.name != conflict.suggestedName &&
                        conflict.path == listOf(draft.directory, conflict.name).filter { it.isNotEmpty() }.joinToString("/") && (draft.name.isBlank() || draft.name.trim() == conflict.name)) { "同名文件信息不匹配" }
                    checkTarget()
                    mutable.update { it.copy(name = conflict.name, phase = "conflict", conflict = conflict, error = null) }
                    return true
                }
                downloadRequested = true
                val output = json.parseToJsonElement(query("files.download_url", buildJsonObject {
                    put("url", draft.url.trim()); put("root", draft.root); put("directory", draft.directory)
                    if(draft.name.isNotBlank()) put("name", draft.name.trim())
                    overwriteToken?.let { put("overwriteToken", it) }
                })).jsonObject
                output["conflict"]?.let { acceptConflict(it); terminal = true; return@launch }
                var task = json.decodeFromJsonElement<TransferProgress>(output)
                id = task.id
                var previous = 0L
                while(true) {
                    checkTarget()
                    val result = task.result?.jsonObject
                    val path = result?.get("path")?.jsonPrimitive?.content
                    check(task.id == id && task.direction == "url_download" && task.root == draft.root && task.unit == "bytes" && validTargetFileName(task.name)) { "下载任务对象不匹配" }
                    check(path == listOf(draft.directory, task.name).filter { it.isNotEmpty() }.joinToString("/") && (draft.name.isBlank() || task.name == draft.name.trim())) { "下载保存位置不匹配" }
                    val total = checkNotNull(result)["totalBytes"]?.jsonPrimitive?.longOrNull
                    check(task.bytesTransferred in previous..1099511627776L && (total == null || total in task.bytesTransferred..1099511627776L)) { "下载进度无效" }
                    previous = task.bytesTransferred
                    mutable.update { it.copy(phase = task.phase, bytes = task.bytesTransferred, total = total, destination = "${fileRootTitle(task.root)}/$path") }
                    if(task.phase in listOf("completed", "failed", "cancelled")) { terminal = true; break }
                    check(task.phase in listOf("connecting", "downloading", "committing")) { "下载状态无效" }
                    delay(300)
                    task = json.decodeFromString(query("task.progress", buildJsonObject { put("id", id) }))
                }
                if (task.phase == "failed") task.result?.jsonObject?.get("conflict")?.let { acceptConflict(it); return@launch }
                check(task.phase != "failed") { task.error ?: "下载失败" }
                if(task.phase == "completed") check(state.value.total == state.value.bytes) { "下载完成长度不匹配" }
            } catch(e: CancellationException) { userCancelled = true; if(token == generation) mutable.update { it.copy(phase = "cancelling") }; throw e }
            catch(e: Exception) { if(token == generation) mutable.update { it.copy(phase = "failed", error = e.message ?: "下载失败") } }
            finally {
                if(!terminal && id != null) withContext(NonCancellable) {
                    try {
                        var cleanup = withTimeout(5000) { json.decodeFromString<TransferProgress>(query("task.cancel", buildJsonObject { put("id", id) })) }
                        while(userCancelled && token == generation) {
                            check(cleanup.id == id && cleanup.direction == "url_download" && cleanup.root == draft.root) { "取消下载任务对象不匹配" }
                            val result = cleanup.result?.jsonObject
                            val path = result?.get("path")?.jsonPrimitive?.content
                            check(validTargetFileName(cleanup.name) && path == listOf(draft.directory, cleanup.name).filter { it.isNotEmpty() }.joinToString("/")) { "取消下载保存位置不匹配" }
                            val total = result?.get("totalBytes")?.jsonPrimitive?.longOrNull
                            check(cleanup.bytesTransferred in state.value.bytes..1099511627776L && (total == null || total in cleanup.bytesTransferred..1099511627776L)) { "取消下载进度无效" }
                            check(cleanup.phase in listOf("connecting", "downloading", "committing", "completed", "failed", "cancelled")) { "取消下载状态无效" }
                            if(cleanup.phase == "completed") check(total == cleanup.bytesTransferred) { "下载完成长度不匹配" }
                            mutable.update { it.copy(phase = if(cleanup.phase == "committing") "committing" else if(cleanup.phase in listOf("completed", "failed", "cancelled")) cleanup.phase else "cancelling",
                                bytes = cleanup.bytesTransferred, total = total, destination = "${fileRootTitle(cleanup.root)}/$path", error = cleanup.error) }
                            if(cleanup.phase in listOf("completed", "failed", "cancelled")) break
                            delay(300)
                            cleanup = withTimeout(5000) { json.decodeFromString(query("task.progress", buildJsonObject { put("id", id) })) }
                        }
                    } catch(e: Exception) {
                        if(userCancelled && token == generation) mutable.update { it.copy(phase = "failed", error = "未能确认下载取消：${e.message}") }
                    }
                }
                if(token == generation) mutable.update {
                    if(userCancelled && id == null && downloadRequested) it.copy(busy = false, phase = "failed", error = "下载请求尚未返回，未能确认取消，请检查目标目录。")
                    else if(userCancelled && id == null) it.copy(busy = false, phase = "cancelled", error = null, overwriteProposal = null)
                    else it.copy(busy = false, overwriteProposal = null)
                }
            }
        }
    }
}
