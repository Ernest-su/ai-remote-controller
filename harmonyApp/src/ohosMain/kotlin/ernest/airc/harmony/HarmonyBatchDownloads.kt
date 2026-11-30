package ernest.airc.harmony

import ernest.airc.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.*

internal class HarmonyBatchDownloads(private val scope: CoroutineScope) {
    private data class DownloadCheckpoint(val name: String, val cacheId: String, val task: TransferProgress)
    private var checkpoint: DownloadCheckpoint? = null
    private data class Batch(val root: String, val directory: String, val deviceId: String)
    private val mutable = MutableStateFlow(BatchTransferState())
    val state = mutable.asStateFlow()
    private val cached = linkedMapOf<String, String>()
    private var archive: String? = null
    private var batch: Batch? = null
    private var job: Job? = null
    private var generation = 0
    private var downloadSession: String? = null

    fun start(root: String, directory: String, names: List<String>, mode: BatchDownloadMode) {
        val previous = state.value
        if (previous.running || previous.paused || previous.readyToSave || previous.saving || names.size !in 1..32 ||
            names.distinct().size != names.size || names.any { !validBatchArchiveName(it) }) return
        val deviceId = HarmonyTransport.status.value?.deviceId?.takeIf(String::isNotBlank) ?: return
        clear()
        batch = Batch(root, directory, deviceId)
        mutable.value = BatchTransferState(names = names.toList(), downloadMode = mode, target = deviceId, noticeId = HarmonyTransport.nextId())
        resume()
    }

    fun resume() {
        val current = batch ?: return
        if (state.value.running || state.value.saving || state.value.readyToSave) return
        if (HarmonyTransport.status.value?.deviceId != current.deviceId) return
        val session = HarmonyTransport.sessionKey ?: return
        val target = runCatching { HarmonyTransport.fileBrowserTarget() }.getOrNull() ?: return
        downloadSession = session
        val token = generation
        mutable.update { it.copy(running = true, paused = false, error = null) }
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var hashingTask: String? = null
            try {
                target.checkCurrent()
                for ((index, name) in state.value.names.withIndex()) {
                    if (name in cached) continue
                    ensureActive()
                    val path = listOf(current.directory, name).filter(String::isNotEmpty).joinToString("/")
                    mutable.update { it.copy(index = index + 1, message = name, bytes = 0, total = 0) }
                    val saved = checkpoint
                    val ready = if (saved == null) {
                        target.prepareDownload(current.root, path) { progress ->
                            hashingTask = progress.id
                            if (token == generation) mutable.update { it.copy(total = progress.sizeBytes) }
                        }.let { DownloadCheckpoint(name, HarmonyTransport.nextId(), it) }.also {
                            checkpoint = it
                            hashingTask = null
                        }
                    } else {
                        check(saved.name == name)
                        val task = Json { ignoreUnknownKeys = true }.decodeFromString<TransferProgress>(
                            target.request("task.progress", buildJsonObject { put("id", saved.task.id) }),
                        )
                        task.requireDataPath()
                        check(task.id == saved.task.id && task.name == name && task.root == current.root &&
                            task.direction == "download" && task.sizeBytes == saved.task.sizeBytes &&
                            task.sha256 == saved.task.sha256 && task.phase in setOf("ready", "completed")) {
                            "原下载任务已变化或失效，请取消后重新选择"
                        }
                        saved
                    }
                    mutable.update { it.copy(total = ready.task.sizeBytes) }
                    val requestId = HarmonyTransport.nextId()
                    val payload = buildJsonObject {
                        put("cacheId", ready.cacheId)
                        put("dataPath", ready.task.dataPath)
                        put("sizeBytes", ready.task.sizeBytes)
                        put("sha256", checkNotNull(ready.task.sha256))
                    }
                    try {
                        HarmonyFileDownloads.call(requestId, "file-download-blocks", payload.toString()) { bytes ->
                            if (token == generation && bytes in 0..ready.task.sizeBytes) mutable.update { it.copy(bytes = bytes) }
                        }
                        target.checkCurrent()
                        cached[name] = ready.cacheId
                        checkpoint = null
                    } finally {
                        dispatch(requestId, "file-download-cancel", "")
                    }
                }
                if (state.value.downloadMode == BatchDownloadMode.ZIP) {
                    val id = HarmonyTransport.nextId()
                    val manifest = buildJsonArray {
                        cached.forEach { (name, fileId) ->
                            add(buildJsonObject { put("name", name); put("id", fileId) })
                        }
                    }
                    mutable.update { it.copy(message = "正在打包 ZIP") }
                    try {
                        HarmonyFileDownloads.call(id, "file-zip", manifest.toString())
                        target.checkCurrent()
                        archive = id
                    } finally {
                        if (archive != id) dispatch(id, "file-drop", "")
                    }
                }
                mutable.update { it.copy(readyToSave = true, message = "已完成摘要校验，可以保存") }
            } catch (error: CancellationException) {
                if (token == generation) mutable.update { it.copy(paused = true, message = "已暂停，连接原设备后可继续") }
                throw error
            } catch (error: Exception) {
                if (token == generation) mutable.update { it.copy(paused = true, error = error.message ?: "批量下载失败") }
            } finally {
                hashingTask?.let { id ->
                    withContext(NonCancellable) { cancelRemoteDownload(target, id) }
                }
                if (token == generation) {
                    downloadSession = null
                    mutable.update { it.copy(running = false) }
                }
            }
        }
    }

    fun connectionChanged() {
        val session = downloadSession ?: return
        if (session != HarmonyTransport.sessionKey) pause()
    }

    fun pause() { if (state.value.running) job?.cancel() }

    fun saveZip() { archive?.let { saveFile(it, "下载文件.zip", zip = true) } }

    fun saveNext() {
        val name = state.value.names.firstOrNull { it !in state.value.savedNames } ?: return
        cached[name]?.let { saveFile(it, name, zip = false) }
    }

    fun saveFolder() {
        if (!state.value.readyToSave || state.value.saving || cached.isEmpty()) return
        val files = cached.toList()
        val payload = buildJsonArray {
            files.forEach { (name, id) -> add(buildJsonObject { put("name", name); put("id", id) }) }
        }
        val token = generation
        mutable.update { it.copy(saving = true, error = null) }
        job = scope.launch {
            try {
                HarmonyFileDownloads.call(HarmonyTransport.nextId(), "file-export-folder", payload.toString()) { count ->
                    if (token == generation && count in 1L..files.size.toLong()) {
                        val saved = files.take(count.toInt()).map { (name, _) -> name }
                        saved.forEach { cached.remove(it) }
                        mutable.update { it.copy(savedNames = (it.savedNames + saved).distinct()) }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (token == generation) mutable.update { it.copy(error = error.message ?: "保存失败") }
            } finally {
                if (token == generation) mutable.update { it.copy(saving = false) }
            }
        }
    }

    private fun saveFile(id: String, name: String, zip: Boolean) {
        if (!state.value.readyToSave || state.value.saving) return
        val token = generation
        mutable.update { it.copy(saving = true, error = null) }
        job = scope.launch {
            try {
                if (HarmonyFileDownloads.call(id, "file-export", name) == "saved" && token == generation) {
                    if (zip) {
                        clearCache()
                        mutable.update { it.copy(readyToSave = false, message = "ZIP 已保存") }
                    } else {
                        cached.remove(name)
                        mutable.update { it.copy(savedNames = it.savedNames + name) }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (token == generation) mutable.update { it.copy(error = error.message ?: "保存失败") }
            } finally {
                if (token == generation) mutable.update { it.copy(saving = false) }
            }
        }
    }

    fun clear() {
        generation++
        job?.cancel()
        checkpoint?.let { pending ->
            dispatch(pending.cacheId, "file-drop", "")
            if (batch?.deviceId == HarmonyTransport.status.value?.deviceId) {
                val target = runCatching { HarmonyTransport.fileBrowserTarget() }.getOrNull()
                if (target != null) scope.launch { cancelRemoteDownload(target, pending.task.id) }
            }
        }
        checkpoint = null
        clearCache()
        batch = null
        downloadSession = null
        mutable.value = BatchTransferState()
    }

    private suspend fun cancelRemoteDownload(target: FileBrowserTarget, id: String) {
        withTimeoutOrNull(5000) {
            runCatching { target.request("task.cancel", buildJsonObject { put("id", id) }) }
        }
    }

    private fun clearCache() {
        cached.values.forEach { dispatch(it, "file-drop", "") }
        cached.clear()
        archive?.let { dispatch(it, "file-drop", "") }
        archive = null
    }
}
