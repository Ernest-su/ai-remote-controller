package ernest.airc

import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

data class CatalogDeliveryState(val busy: Boolean = false, val message: String? = null, val error: String? = null)

/** Captures one connection before upload and retains it through inspection and installation. */
class CatalogDeliveryController(private val scope: CoroutineScope, private val runtime: RuntimeConnection,
    private val installation: AppInstallationController) : AutoCloseable {
    private val transfer = RuntimeTransferClient(runtime)
    private val mutable = MutableStateFlow(CatalogDeliveryState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var generation = 0
    private var installationNoticeId: String? = null
    fun clear() {
        generation++
        job?.cancel()
        installationNoticeId = null
        mutable.value = CatalogDeliveryState()
    }
    fun cancel() { job?.cancel() }
    fun dismissPending() {
        cancel()
        if (installationNoticeId != null && installationNoticeId == installation.state.value.noticeId) {
            installation.dismissPending()
        }
    }
    fun push(file: File, sha256: String, packageName: String, versionCode: Long, update: Boolean, available: Boolean) {
        if (!available || state.value.busy || installation.state.value.busy) return
        val token = generation
        mutable.value = CatalogDeliveryState(busy = true, message = "正在推送 APK")
        job = scope.launch {
            val json = Json { ignoreUnknownKeys = true }
            var taskId: String? = null
            var target: RuntimeTransferTarget? = null
            var terminal = false
            try {
                val destination = runtime.transferTarget(); target = destination
                val path = "library-${java.util.UUID.randomUUID()}.apk"
                transfer.uploadAt(destination, path, file.length(), sha256, file::inputStream) { progress ->
                    if (token == generation) mutable.update { it.copy(message = "正在推送 APK：${progress.bytesTransferred} / ${file.length()} 字节") }
                }
                var task = json.decodeFromString<TransferProgress>(runtime.requestAt(destination, "apps.apk_info", buildJsonObject { put("root", "inbox"); put("path", path) }))
                taskId = task.id
                while (true) {
                    runtime.checkTransferTarget(destination)
                    check(task.id == taskId && task.direction == "apk_inspect" && task.root == "inbox" && task.name == path) { "APK 解析对象不匹配" }
                    if (token == generation) mutable.update { it.copy(message = "正在核对电视上的 APK") }
                    if (task.phase in listOf("completed", "failed", "cancelled")) { terminal = true; break }
                    delay(300)
                    task = json.decodeFromString(runtime.requestAt(destination, "task.progress", buildJsonObject { put("id", taskId) }))
                }
                check(task.phase == "completed") { task.error ?: "电视 APK 解析失败" }
                val apk = json.decodeFromJsonElement<TargetApkInfo>(checkNotNull(task.result))
                check(apk.root == "inbox" && apk.path == path && apk.packageName == packageName && apk.versionCode == versionCode && apk.sha256 == sha256 && apk.sizeBytes == file.length()) { "电视 APK 与已下载文件不一致" }
                runtime.checkTransferTarget(destination)
                currentCoroutineContext().ensureActive()
                check(!installation.state.value.busy) { "已有其他安装任务，请稍后重试" }
                installation.prepareCatalog(apk, update, destination)
                installationNoticeId = installation.state.value.noticeId
                if (token == generation) mutable.update { it.copy(message = "推送完成，正在准备安装确认") }
            } catch (e: CancellationException) { if (token == generation) mutable.value = CatalogDeliveryState(message = "已取消推送"); throw e }
            catch (e: Exception) { if (token == generation) mutable.value = CatalogDeliveryState(error = e.message ?: "推送失败") }
            finally {
                if (!terminal && taskId != null && target != null) withContext(NonCancellable) { withTimeoutOrNull(5000) { runCatching {
                    runtime.checkTransferTarget(target); runtime.requestAt(target, "task.cancel", buildJsonObject { put("id", taskId) })
                } } }
                if (token == generation) mutable.update { it.copy(busy = false) }
            }
        }
    }
    override fun close() { clear(); transfer.close() }
}
