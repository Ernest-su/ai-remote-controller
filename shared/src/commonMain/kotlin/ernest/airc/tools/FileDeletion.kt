package ernest.airc

import kotlinx.coroutines.*
import kotlinx.serialization.json.*

interface FileActionTarget : FileBrowserTarget {
    suspend fun approveFile(args: JsonObject): String
}

suspend fun FileActionTarget.prepareDeletion(root: String, path: String, recursive: Boolean): FileActionProposal =
    Json { ignoreUnknownKeys = true }.decodeFromString<FileActionProposal>(
        request("files.delete", buildJsonObject {
            put("root", root)
            put("path", path)
            put("recursive", recursive)
        }),
    ).also {
        check(it.kind == "delete" && it.approvalRequired && it.root == root && it.path == path &&
            it.recursive == recursive) { "操作确认信息不匹配" }
    }

suspend fun FileActionTarget.runDeletion(
    response: String,
    proposal: FileActionProposal,
    onProgress: (TransferProgress) -> Unit,
) {
    val json = Json { ignoreUnknownKeys = true }
    checkCurrent()
    var task = json.decodeFromString<TransferProgress>(response)
    val id = task.id
    fun checkTask(value: TransferProgress) {
        check(value.id == id && value.direction == "delete" && value.root == proposal.root &&
            value.name == proposal.path) { "删除任务响应不匹配" }
    }
    checkTask(task)
    val terminal = setOf("completed", "failed", "cancelled")
    try {
        while (true) {
            checkCurrent()
            onProgress(task)
            if (task.phase in terminal) break
            currentCoroutineContext().ensureActive()
            delay(300)
            val next = json.decodeFromString<TransferProgress>(
                request("task.progress", buildJsonObject { put("id", id) }),
            )
            checkTask(next)
            task = next
        }
        check(task.phase == "completed") { task.error ?: "删除未完成" }
    } catch (error: Exception) {
        if (task.phase !in terminal) withContext(NonCancellable) {
            withTimeoutOrNull(5_000) {
                runCatching {
                    checkCurrent()
                    request("task.cancel", buildJsonObject { put("id", id) })
                }
            }
        }
        throw error
    }
}

suspend fun FileActionTarget.submitDeletion(
    proposal: FileActionProposal,
    confirm: suspend () -> Boolean,
): String {
    checkCurrent()
    var submitted = false
    try {
        if (!confirm()) throw CancellationException("已取消操作")
        checkCurrent()
        submitted = true
        return try {
            withContext(NonCancellable) {
                withTimeout(5_000) { approveFile(buildJsonObject { put("id", proposal.id) }) }
            }
        } catch (error: TimeoutCancellationException) {
            throw IllegalStateException("未收到删除任务回执，请刷新核对目标状态", error)
        }
    } finally {
        if (!submitted) withContext(NonCancellable) {
            withTimeoutOrNull(5_000) {
                runCatching {
                    checkCurrent()
                    approveFile(buildJsonObject { put("id", proposal.id); put("accepted", false) })
                }
            }
        }
    }
}

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
class FileDeletionController(private val scope: CoroutineScope, private val capture: () -> FileActionTarget) {
    private val mutable = kotlinx.coroutines.flow.MutableStateFlow(FileTransferState(operation = "delete"))
    val state: kotlinx.coroutines.flow.StateFlow<FileTransferState> = mutable
    private var operation: Job? = null
    private var approval: CompletableDeferred<Boolean>? = null
    private var generation = 0L

    fun delete(root: String, path: String, recursive: Boolean, onComplete: () -> Unit) {
        if (operation?.isCompleted == false || root !in setOf("downloads", "inbox", "full") ||
            path.split('/').any { !validTargetFileName(it) }) return
        val target = try { capture() } catch (error: Exception) {
            mutable.value = FileTransferState(operation = "delete", phase = "failed", error = error.message)
            return
        }
        val token = ++generation
        mutable.value = FileTransferState(
            operation = "delete", root = root, path = path, running = true, phase = "preparing",
            noticeId = kotlin.uuid.Uuid.random().toString(), unit = "items",
        )
        operation = scope.launch {
            fun update(transform: (FileTransferState) -> FileTransferState) {
                if (generation == token) mutable.value = transform(mutable.value)
            }
            try {
                val proposal = target.prepareDeletion(root, path, recursive)
                val decision = CompletableDeferred<Boolean>()
                approval = decision
                update { it.copy(proposal = proposal, phase = "awaiting_approval") }
                val response = try {
                    target.submitDeletion(proposal) {
                        decision.await().also { if (it) update { state -> state.copy(proposal = null, phase = "committing") } }
                    }
                } finally {
                    if (approval === decision) approval = null
                }
                target.runDeletion(response, proposal) { progress ->
                    update { it.copy(phase = progress.phase, bytes = progress.bytesTransferred, name = progress.name, unit = progress.unit) }
                }
            } catch (error: CancellationException) {
                update { it.copy(phase = "cancelled") }
                throw error
            } catch (error: Exception) {
                update { it.copy(phase = "failed", error = error.message ?: "删除失败") }
            } finally {
                update { it.copy(running = false, proposal = null) }
                if (generation == token) onComplete()
            }
        }
    }

    fun confirm(accepted: Boolean) { approval?.complete(accepted) }

    fun cancel() { operation?.cancel() }

    fun dismissPending() {
        val decision = approval
        if (decision != null) decision.complete(false)
        else if (state.value.phase == "preparing") cancel()
    }

    fun clear() {
        generation++
        cancel()
        approval = null
        mutable.value = FileTransferState(operation = "delete")
    }
}
