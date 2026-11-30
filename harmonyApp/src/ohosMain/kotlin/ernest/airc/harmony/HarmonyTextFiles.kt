package ernest.airc.harmony

import ernest.airc.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.*

internal class HarmonyTextFiles(private val scope: CoroutineScope) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutable = MutableStateFlow(FileTextState())
    val state = mutable.asStateFlow()
    private val transfer = MutableStateFlow(FileTransferState())
    val saveState = transfer.asStateFlow()
    private var target: FileActionTarget? = null
    private var allowWrite = false
    private var original: HarmonyDecodedText? = null
    private var approval: CompletableDeferred<Boolean>? = null
    private var job: Job? = null
    private var generation = 0

    fun open(root: String, path: String, writable: Boolean) {
        val connection = runCatching { HarmonyTransport.fileActionTarget() }.getOrNull() ?: return
        close()
        target = connection
        allowWrite = writable
        mutable.value = FileTextState(open = true, root = root, path = path)
        load()
    }

    fun load(approved: Boolean = false) {
        val connection = target ?: return
        val document = state.value
        if (!document.open || document.loading || document.saving) return
        val token = generation
        mutable.update { it.copy(loading = true, warning = false, error = null) }
        job = scope.launch {
            try {
                withTimeout(30_000) {
                    connection.usePreview(document.root, document.path) { descriptor, id ->
                        if (token != generation) return@usePreview
                        val size = descriptor.sizeBytes
                        if (size > TEXT_WARNING_BYTES && !approved) {
                            mutable.update { it.copy(sizeBytes = size, loading = false, warning = true) }
                            return@usePreview
                        }
                        val partial = size > TEXT_EDIT_BYTES
                        val decoded = readHarmonyText(descriptor, id, if (partial) TEXT_WARNING_BYTES else TEXT_EDIT_BYTES)
                        connection.checkCurrent()
                        if (token != generation) return@usePreview
                        original = decoded
                        mutable.update { it.copy(
                            sizeBytes = size, loading = false, partial = partial, text = decoded.text,
                            draft = decoded.text, encoding = decoded.encoding,
                            writable = allowWrite && !partial && decoded.sha256?.matches(Regex("[a-f0-9]{64}")) == true,
                        ) }
                    }
                }
            } catch (_: TimeoutCancellationException) {
                if (token == generation) mutable.update { it.copy(loading = false, error = "文本加载超时") }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (token == generation) mutable.update { it.copy(loading = false, error = error.message ?: "无法读取文本") }
            }
        }
    }

    fun edit(value: String) {
        if (!state.value.writable || state.value.saving) return
        if (value.length > TEXT_EDIT_BYTES) {
            mutable.update { it.copy(error = "草稿超出大小上限") }
            return
        }
        mutable.update { it.copy(draft = value, message = null, error = null) }
    }

    fun save() {
        val document = state.value
        val decoded = original ?: return
        val connection = target ?: return
        if (!document.writable || !document.dirty || document.saving || document.loading) return
        val token = generation
        val id = HarmonyTransport.nextId()
        mutable.update { it.copy(saving = true, error = null, message = null) }
        transfer.value = FileTransferState(root = document.root, path = document.path, running = true, phase = "preparing")
        job = scope.launch {
            var taskId: String? = null
            var committed = false
            try {
                connection.checkCurrent()
                val encoded = buildJsonObject {
                    put("text", document.draft)
                    put("encoding", decoded.encoding)
                    put("bom", decoded.bom)
                }
                val hash = json.decodeFromString<UploadHash>(HarmonyFileDownloads.call(id, "file-text-encode", encoded.toString()))
                check(hash.size in 0..TEXT_EDIT_BYTES.toLong() && hash.sha256.matches(Regex("[a-f0-9]{64}")))
                val overwriteToken = approveOverwrite(connection, document, checkNotNull(decoded.sha256), token)
                val initial = json.decodeFromString<TransferProgress>(connection.request("task.start", buildJsonObject {
                    put("root", document.root); put("path", document.path); put("direction", "upload")
                    put("sizeBytes", hash.size); put("sha256", hash.sha256); put("overwriteToken", overwriteToken)
                }))
                initial.requireDataPath()
                check(initial.matches(document, hash) && initial.phase == "awaiting_upload" && initial.bytesTransferred == 0L) {
                    initial.error ?: "文本保存任务不匹配"
                }
                taskId = initial.id
                if (token == generation) transfer.update { it.copy(phase = "uploading", total = hash.size) }
                connection.checkCurrent()
                val result = json.decodeFromString<TransferProgress>(HarmonyFileDownloads.call(id, "file-text-save", initial.dataPath))
                connection.checkCurrent()
                check(result.id == initial.id && result.matches(document, hash) &&
                    result.phase == "completed" && result.bytesTransferred == hash.size) { "文本保存回执校验失败" }
                committed = true
                if (token == generation) {
                    original = decoded.copy(text = document.draft, sha256 = hash.sha256)
                    mutable.update { it.copy(text = document.draft, sizeBytes = hash.size, message = "已保存回被控设备，摘要校验通过") }
                    transfer.update { it.copy(phase = "completed", bytes = hash.size) }
                }
            } catch (error: CancellationException) {
                if (token == generation) transfer.update { it.copy(phase = "cancelled") }
                throw error
            } catch (error: Exception) {
                if (token == generation) {
                    mutable.update { it.copy(error = error.message ?: "保存失败，草稿已保留") }
                    transfer.update { it.copy(phase = "failed") }
                }
            } finally {
                dispatch(id, "file-upload-cancel", "")
                if (!committed && taskId != null) withContext(NonCancellable) {
                    withTimeoutOrNull(5000) { runCatching { connection.request("task.cancel", buildJsonObject { put("id", taskId) }) } }
                }
                if (token == generation) {
                    mutable.update { it.copy(saving = false) }
                    transfer.update { it.copy(running = false, proposal = null) }
                }
            }
        }
    }

    private suspend fun approveOverwrite(connection: FileActionTarget, document: FileTextState, digest: String, token: Int): String =
        connection.confirmHarmonyOverwrite(document.root, document.path, digest) { proposal ->
            val decision = CompletableDeferred<Boolean>()
            approval = decision
            if (token == generation) transfer.update { it.copy(proposal = proposal, phase = "awaiting_approval") }
            try {
                decision.await()
            } finally {
                if (approval === decision) approval = null
                if (token == generation) transfer.update { it.copy(proposal = null) }
            }
        }

    private fun TransferProgress.matches(document: FileTextState, hash: UploadHash) =
        direction == "upload" && root == document.root && name == document.path.substringAfterLast('/') &&
            sizeBytes == hash.size && sha256 == hash.sha256

    fun confirm(accepted: Boolean) { approval?.complete(accepted) }
    fun cancel() { job?.cancel() }

    fun close() {
        generation++
        cancel()
        target = null
        original = null
        mutable.value = FileTextState()
        transfer.value = FileTransferState()
    }
}
