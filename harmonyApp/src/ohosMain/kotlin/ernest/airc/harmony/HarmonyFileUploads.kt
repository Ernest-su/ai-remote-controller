package ernest.airc.harmony

import ernest.airc.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
internal data class HarmonyUploadSource(val key: String, val name: String, val size: Long)

@Serializable
internal data class UploadHash(val size: Long, val sha256: String)

internal class HarmonyFileUploads(private val scope: CoroutineScope) {
    private class Batch(val deviceId: String, val root: String, val directory: String,
        val files: List<HarmonyUploadSource>) {
        var next = 0
        var checkpoint: TransferProgress? = null
        var hash: UploadHash? = null
    }

    private var batch: Batch? = null
    private var batchSession: String? = null
    private var batchJob: Job? = null
    private var cancellingBatch = false

    private val json = Json { ignoreUnknownKeys = true }
    private val mutable = MutableStateFlow(FileTransferState())
    val state = mutable.asStateFlow()
    private val selected = MutableStateFlow(emptyList<HarmonyUploadSource>())
    val sources = selected.asStateFlow()
    private val picking = MutableStateFlow(false)
    val selecting = picking.asStateFlow()
    private var job: Job? = null
    private var approval: CompletableDeferred<Boolean>? = null
    private var generation = 0

    fun select() = selectSources("file-upload-select", "")

    fun prepareShared(token: String, ready: () -> Unit, failed: (String) -> Unit) =
        selectSources("file-upload-shared", token, ready, failed)

    private fun selectSources(
        operation: String, payload: String, ready: () -> Unit = {}, failed: (String) -> Unit = {},
    ) {
        if (picking.value || state.value.running) return
        val token = generation
        picking.value = true
        job = scope.launch {
            try {
                val result = HarmonyFileDownloads.call(HarmonyTransport.nextId(), operation, payload)
                if (result.isNotEmpty() && token == generation) {
                    val files = json.decodeFromString<List<HarmonyUploadSource>>(result)
                    check(files.size in 1..32 && files.all { validTargetFileName(it.name) }) { "存在不支持的文件名" }
                    check(files.size == files.map { it.name }.distinct().size) { "请选择名称不重复的文件" }
                    selected.value = files
                    ready()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (token == generation) {
                    selected.value = emptyList()
                    val message = error.message ?: "无法读取所选文件"
                    if (batch == null) mutable.value = FileTransferState(error = message, phase = "failed")
                    else mutable.update { it.copy(error = message) }
                    failed(message)
                }
            } finally {
                if (token == generation) picking.value = false
            }
        }
    }

    fun upload(root: String, directory: String, name: String?, overwrite: Boolean = false, refresh: () -> Unit) {
        if (state.value.running || picking.value || batch != null) return
        val files = selected.value.takeIf { it.isNotEmpty() } ?: return
        if (name != null && (!validTargetFileName(name) || files.size != 1)) return
        if (overwrite && name == null) return
        if (files.size > 1) {
            val device = HarmonyTransport.status.value?.deviceId?.takeIf(String::isNotBlank) ?: return
            if (!dispatch("", "file-upload-retain-sources", json.encodeToString(files.map { it.key }))) return
            batch = Batch(device, root, directory, files)
            mutable.value = FileTransferState(root = root, path = directory, noticeId = HarmonyTransport.nextId())
            resumeBatch(refresh)
            return
        }
        val target = runCatching { HarmonyTransport.fileActionTarget() }.getOrNull() ?: return
        val token = generation
        val id = HarmonyTransport.nextId()
        mutable.value = FileTransferState(
            sourceName = files.singleOrNull()?.name, root = root, path = directory,
            running = true, phase = "preparing", noticeId = id,
        )
        job = scope.launch {
            var completed = 0
            fun update(change: (FileTransferState) -> FileTransferState) {
                if (token == generation) mutable.value = change(mutable.value)
            }
            try {
                for (source in files) {
                    ensureActive()
                    val outputName = name ?: source.name
                    val path = listOf(directory, outputName).filter(String::isNotEmpty).joinToString("/")
                    update { it.copy(name = outputName, path = path, phase = "hashing_source", total = source.size, bytes = 0) }
                    transfer(target, id, root, path, source, overwrite, ::update)
                    completed++
                }
                update { it.copy(phase = "completed") }
            } catch (error: CancellationException) {
                update { it.copy(phase = "cancelled") }
                throw error
            } catch (error: Exception) {
                val message = error.message ?: "上传失败"
                update { it.copy(phase = "failed", error = if (completed > 0) "已上传 $completed 个文件。$message" else message) }
            } finally {
                update { it.copy(running = false, proposal = null) }
                if (token == generation && completed > 0) refresh()
            }
        }
    }

    val hasBatch: Boolean get() = batch != null

    fun canResumeBatch(deviceId: String?) = batch?.deviceId == deviceId && deviceId != null

    fun resumeBatch(refresh: () -> Unit) {
        val current = batch ?: return
        if (state.value.running || cancellingBatch || !canResumeBatch(HarmonyTransport.status.value?.deviceId)) return
        val session = HarmonyTransport.sessionKey ?: return
        val target = runCatching { HarmonyTransport.fileActionTarget() }.getOrNull() ?: return
        batchSession = session
        val token = generation
        mutable.update { it.copy(running = true, phase = "preparing", error = null) }
        batchJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            fun update(change: (FileTransferState) -> FileTransferState) {
                if (token == generation) mutable.update(change)
            }
            try {
                while (current.next < current.files.size) {
                    ensureActive()
                    val source = current.files[current.next]
                    val path = listOf(current.directory, source.name).filter(String::isNotEmpty).joinToString("/")
                    update { it.copy(name = source.name, path = path, phase = "hashing_source", total = source.size, bytes = 0) }
                    transfer(target, HarmonyTransport.nextId(), current.root, path, source, false, ::update, current)
                    current.next++
                    current.checkpoint = null
                    current.hash = null
                }
                update { it.copy(phase = "completed") }
                releaseBatch()
            } catch (error: CancellationException) {
                if (!cancellingBatch) update { it.copy(phase = "paused") }
                throw error
            } catch (error: Exception) {
                if (!cancellingBatch) update {
                    it.copy(phase = "paused", error = "已上传 ${current.next} / ${current.files.size} 个文件。"
                        + (error.message ?: "批量上传中断"))
                }
            } finally {
                if (token == generation) {
                    batchSession = null
                    if (!cancellingBatch) update { it.copy(running = false) }
                    if (current.next > 0 && HarmonyTransport.sessionKey == session) refresh()
                }
            }
        }
    }

    fun pauseBatch() { batchJob?.cancel() }

    fun connectionChanged() {
        val session = batchSession ?: return
        if (session != HarmonyTransport.sessionKey) pauseBatch()
    }

    fun cancelUpload() {
        val current = batch
        if (current == null) {
            cancel()
            return
        }
        if (cancellingBatch) return
        cancellingBatch = true
        val active = batchJob
        active?.cancel()
        val token = generation
        mutable.update { it.copy(running = true, phase = "cancelling") }
        scope.launch {
            try {
                active?.join()
                if (canResumeBatch(HarmonyTransport.status.value?.deviceId)) {
                    val target = runCatching { HarmonyTransport.fileActionTarget() }.getOrNull()
                    current.checkpoint?.id?.let { id ->
                        withTimeoutOrNull(5000) {
                            runCatching { target?.request("task.cancel", buildJsonObject { put("id", id) }) }
                        }
                    }
                }
            } finally {
                if (token == generation) {
                    releaseBatch()
                    mutable.update { it.copy(running = false, phase = "cancelled") }
                }
            }
        }
    }

    private fun releaseBatch() {
        batch = null
        batchSession = null
        cancellingBatch = false
        dispatch("", "file-upload-retain-sources", "[]")
    }

    private suspend fun transfer(target: FileActionTarget, callId: String, root: String, path: String,
        source: HarmonyUploadSource, overwrite: Boolean, update: ((FileTransferState) -> FileTransferState) -> Unit,
        resumable: Batch? = null,
    ) {
        var taskId: String? = null
        var completed = false
        try {
            target.checkCurrent()
            val hash = json.decodeFromString<UploadHash>(HarmonyFileDownloads.call(callId, "file-upload-hash", source.key) { count ->
                update { it.copy(bytes = count) }
            })
            check(hash.size == source.size && hash.sha256.matches(Regex("[a-f0-9]{64}"))) { "源文件已变化，请重新选择" }
            check(resumable?.hash?.let { it == hash } != false) { "源文件内容已变化，请取消后重新选择" }
            val checkpoint = resumable?.checkpoint
            val overwriteToken = if (overwrite) target.confirmHarmonyOverwrite(root, path) { proposal ->
                val decision = CompletableDeferred<Boolean>()
                approval = decision
                update { it.copy(phase = "awaiting_approval", proposal = proposal) }
                try {
                    decision.await()
                } finally {
                    if (approval === decision) approval = null
                    update { it.copy(proposal = null) }
                }
            } else null
            val initial = if (checkpoint == null) json.decodeFromString<TransferProgress>(target.request("task.start", buildJsonObject {
                put("direction", "upload")
                put("root", root)
                put("path", path)
                put("sizeBytes", hash.size)
                put("sha256", hash.sha256)
                overwriteToken?.let { put("overwriteToken", it) }
            })) else json.decodeFromString<TransferProgress>(target.request("task.progress", buildJsonObject {
                put("id", checkpoint.id)
            }))
            initial.requireDataPath()
            if (checkpoint == null && resumable != null && initial.matchesUpload(root, path, hash)) {
                resumable.checkpoint = initial
                resumable.hash = hash
            }
            check(initial.matchesUpload(root, path, hash) &&
                (if (checkpoint == null) initial.bytesTransferred == 0L && initial.phase == "awaiting_upload"
                else initial.id == checkpoint.id && initial.dataPath == checkpoint.dataPath &&
                    initial.bytesTransferred in checkpoint.bytesTransferred..hash.size &&
                    (initial.phase == "awaiting_upload" || initial.phase == "completed" && initial.bytesTransferred == hash.size))) {
                initial.error ?: "上传任务与目标文件不匹配"
            }
            taskId = initial.id
            if (initial.phase == "completed") {
                completed = true
                update { it.copy(bytes = hash.size) }
                return
            }
            var offset = initial.bytesTransferred
            update { it.copy(phase = "uploading", bytes = offset) }
            do {
                target.checkCurrent()
                val amount = minOf(4L * 1024 * 1024, hash.size - offset)
                val payload = buildJsonObject {
                    put("key", source.key)
                    put("path", initial.dataPath)
                    put("size", hash.size)
                    put("offset", offset)
                }
                val next = json.decodeFromString<TransferProgress>(
                    HarmonyFileDownloads.call(callId, "file-upload-chunk", payload.toString()),
                )
                target.checkCurrent()
                offset += amount
                check(next.id == initial.id && next.dataPath == initial.dataPath &&
                    next.matchesUpload(root, path, hash) && next.bytesTransferred == offset &&
                    next.phase == if (offset == hash.size) "completed" else "awaiting_upload") {
                    next.error ?: "上传分块回执不匹配"
                }
                if (resumable != null) resumable.checkpoint = next
                update { it.copy(bytes = offset) }
            } while (offset < hash.size)
            completed = true
        } finally {
            dispatch(callId, "file-upload-cancel", "")
            if (!completed && taskId != null && resumable == null) withContext(NonCancellable) {
                withTimeoutOrNull(5000) {
                    runCatching { target.request("task.cancel", buildJsonObject { put("id", taskId) }) }
                }
            }
        }
    }

    private fun TransferProgress.matchesUpload(root: String, path: String, hash: UploadHash): Boolean =
        direction == "upload" && this.root == root && name == path.substringAfterLast('/') &&
            sizeBytes == hash.size && sha256 == hash.sha256

    fun confirm(accepted: Boolean) { approval?.complete(accepted) }

    fun cancel() { job?.cancel() }

    fun clear() {
        generation++
        cancel()
        batchJob?.cancel()
        releaseBatch()
        selected.value = emptyList()
        picking.value = false
        mutable.value = FileTransferState()
        dispatch("", "file-upload-clear", "")
    }
}

internal suspend fun FileActionTarget.confirmHarmonyOverwrite(
    root: String, path: String, expectedSha256: String? = null,
    confirm: suspend (FileActionProposal) -> Boolean,
): String {
    val payload = request("files.prepare_overwrite", buildJsonObject {
        put("root", root)
        put("path", path)
        expectedSha256?.let { put("expectedSha256", it) }
    })
    val proposal = Json { ignoreUnknownKeys = true }.decodeFromString<FileActionProposal>(payload)
    check(proposal.kind == "overwrite" && proposal.root == root && proposal.path == path &&
        proposal.approvalRequired && !proposal.directory && !proposal.symlink) { "覆盖授权与目标文件不匹配" }
    var submitted = false
    try {
        if (!confirm(proposal)) throw CancellationException("已取消覆盖")
        checkCurrent()
        val response = approveFile(buildJsonObject { put("id", proposal.id) })
        submitted = true
        return Json.parseToJsonElement(response).jsonObject.getValue("id").jsonPrimitive.content
    } finally {
        if (!submitted) withContext(NonCancellable) {
            withTimeoutOrNull(5000) {
                runCatching { approveFile(buildJsonObject { put("id", proposal.id); put("accepted", false) }) }
            }
        }
    }
}
