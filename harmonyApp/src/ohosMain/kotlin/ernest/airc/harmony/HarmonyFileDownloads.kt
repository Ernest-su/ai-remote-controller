package ernest.airc.harmony

import ernest.airc.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object HarmonyFileDownloads {
    private data class Operation(val result: CompletableDeferred<String>, val onProgress: (Long) -> Unit)
    private val pending = mutableMapOf<String, Operation>()

    suspend fun call(id: String, operation: String, value: String, onProgress: (Long) -> Unit = {}): String {
        val response = Operation(CompletableDeferred(), onProgress)
        check(id !in pending)
        pending[id] = response
        return try {
            check(dispatch(id, operation, value)) { "文件操作不可用" }
            response.result.await()
        } finally {
            pending.remove(id)
        }
    }

    fun receive(id: String, kind: String, value: String) {
        val operation = pending[id] ?: return
        when (kind) {
            "file-progress" -> value.toLongOrNull()?.let(operation.onProgress)
            "file-result" -> operation.result.complete(value)
            "file-error" -> operation.result.completeExceptionally(IllegalStateException(value))
        }
    }
}

internal class HarmonyFileDownloadController(private val scope: CoroutineScope) {
    private val mutable = MutableStateFlow(FileTransferState(operation = "download"))
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var cache: String? = null
    private var generation = 0

    fun start(root: String, path: String) {
        if (state.value.running) return
        val target = try { HarmonyTransport.fileBrowserTarget() } catch (_: Exception) {
            mutable.value = FileTransferState(operation = "download", phase = "failed", error = "请先连接设备")
            return
        }
        clear()
        val token = generation
        val id = HarmonyTransport.nextId()
        mutable.value = FileTransferState(operation = "download", running = true, phase = "hashing", root = root, path = path, noticeId = id)
        job = scope.launch {
            fun update(transform: (FileTransferState) -> FileTransferState) {
                if (token == generation) mutable.value = transform(mutable.value)
            }
            try {
                val ready = target.fetchVerifiedFile(id, root, path, onPrepare = { progress ->
                    update { it.copy(phase = progress.phase, total = progress.sizeBytes, name = progress.name) }
                }, onBytes = { count ->
                    update { it.copy(phase = "downloading", bytes = count) }
                })
                cache = id
                update { it.copy(phase = "completed", bytes = ready.sizeBytes, readyToSave = true) }
            } catch (error: CancellationException) {
                update { it.copy(phase = "cancelled") }
                throw error
            } catch (error: Exception) {
                update { it.copy(phase = "failed", error = error.message ?: "下载失败") }
            } finally {
                update { it.copy(running = false) }
            }
        }
    }

    fun cancel() { job?.cancel() }

    fun export() {
        val id = cache ?: return
        if (state.value.running) return
        val token = generation
        val name = state.value.name
        mutable.value = state.value.copy(running = true, phase = "saving", error = null)
        job = scope.launch {
            try {
                if (HarmonyFileDownloads.call(id, "file-export", name) == "saved" && token == generation) {
                    cache = null
                    mutable.value = state.value.copy(readyToSave = false)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (token == generation) mutable.value = state.value.copy(error = error.message)
            } finally {
                if (token == generation) mutable.value = state.value.copy(running = false, phase = "completed")
            }
        }
    }

    fun clear() {
        generation++
        cancel()
        cache?.let { dispatch(it, "file-drop", "") }
        cache = null
        mutable.value = FileTransferState(operation = "download")
    }
}

internal suspend fun FileBrowserTarget.fetchVerifiedFile(
    id: String,
    root: String,
    path: String,
    onPrepare: (TransferProgress) -> Unit,
    onBytes: (Long) -> Unit,
): TransferProgress {
    var task: TransferProgress? = null
    var retained = false
    try {
        val ready = prepareDownload(root, path) {
            task = it
            onPrepare(it)
        }
        val descriptor = buildJsonObject {
            put("dataPath", ready.dataPath)
            put("sizeBytes", ready.sizeBytes)
            put("sha256", checkNotNull(ready.sha256))
        }
        checkCurrent()
        HarmonyFileDownloads.call(id, "file-download", descriptor.toString()) { count ->
            if (count in 0..ready.sizeBytes) onBytes(count)
        }
        checkCurrent()
        retained = true
        return ready
    } finally {
        if (!retained) {
            dispatch(id, "file-drop", "")
            val taskId = task?.id
            if (taskId != null) withContext(NonCancellable) {
                withTimeoutOrNull(5000) {
                    runCatching { request("task.cancel", buildJsonObject { put("id", taskId) }) }
                }
            }
        }
    }
}
