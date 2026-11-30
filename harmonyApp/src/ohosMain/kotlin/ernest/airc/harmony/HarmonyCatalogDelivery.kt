package ernest.airc.harmony

import ernest.airc.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal data class HarmonyCatalogDeliveryState(
    val busy: Boolean = false,
    val info: TargetApkInfo? = null,
    val message: String? = null,
    val error: String? = null,
)

private class CatalogInstallation(scope: CoroutineScope) :
    TargetAppInstallationController(scope, HarmonyTransport::appInstallationTarget) {
    fun submit(apk: TargetApkInfo, replace: Boolean, target: AppInstallationTarget) =
        prepareCatalogApk(apk, replace) { target }
}

internal class HarmonyCatalogDelivery(private val scope: CoroutineScope) {
    private val mutable = MutableStateFlow(HarmonyCatalogDeliveryState())
    val state = mutable.asStateFlow()
    private val installation = CatalogInstallation(scope)
    val installationState = installation.state
    private var target: AppInstallationTarget? = null
    private var job: Job? = null
    private var generation = 0

    fun download(app: CatalogApp) = download(app.url, app)

    fun downloadAddress(address: String) = download(address, null)

    @OptIn(ExperimentalUuidApi::class)
    private fun download(address: String, app: CatalogApp?) {
        if (state.value.busy || installationState.value.busy) return
        val connection = runCatching { HarmonyTransport.catalogTarget() }.getOrNull() ?: return
        val fileName = "library-${Uuid.random()}.apk"
        val token = ++generation
        target = null
        installation.clear()
        mutable.value = HarmonyCatalogDeliveryState(busy = true, message = "被控设备正在下载 ${app?.name ?: "APK"}")
        job = scope.launch {
            val download = UrlDownloadController(this, ::parseHarmonyDownloadAddress, { connection }) { _, _ ->
                error("No catalog download target")
            }
            val inspection = ApkInspectionController(this, FileBrowserConnection { connection }) { _, _ ->
                error("No catalog inspection target")
            }
            try {
                check(download.validUrl(address)) { "APK 下载地址无效" }
                download.directory("inbox", "")
                download.editUrl(address)
                download.editName(fileName)
                download.start(available = true)
                val limit = app?.sizeBytes ?: 4L * 1024 * 1024 * 1024
                val downloaded = download.state.first { !it.busy || it.bytes > limit || (it.total ?: 0L) > limit }
                if (downloaded.busy) download.cancel()
                connection.checkCurrent()
                check(downloaded.phase == "completed" && downloaded.bytes in 1..limit &&
                    (app == null || downloaded.bytes == app.sizeBytes)) {
                    downloaded.error ?: "APK 下载未完成，或大小与列表不一致"
                }
                if (token == generation) mutable.update { it.copy(message = "正在核对被控设备上的 APK") }
                inspection.inspect("inbox", fileName, available = true)
                val result = inspection.state.first { !it.busy }
                connection.checkCurrent()
                val apk = result.info ?: error(result.error ?: "无法解析 APK")
                check(apk.root == "inbox" && apk.path == fileName && apk.split.isNullOrEmpty() &&
                    apk.sizeBytes == downloaded.bytes) { "APK 与下载文件不匹配，或需要拆分包安装" }
                if (app != null) {
                    check(apk.packageName == app.packageName && apk.versionCode == app.versionCode &&
                        apk.versionName == app.versionName && apk.minSdk == app.minSdk) {
                        "APK 包名、版本或最低 Android 要求与列表不符"
                    }
                    check(apk.abis.toSet() == catalogAbis(app.abis)) { "APK 适用架构与列表不符" }
                    check(app.sha256 == null || apk.sha256 == app.sha256) { "APK SHA-256 与列表不符" }
                }
                if (token == generation) {
                    target = connection
                    mutable.value = HarmonyCatalogDeliveryState(info = apk)
                }
            } catch (error: CancellationException) {
                if (token == generation) mutable.value = HarmonyCatalogDeliveryState(message = "已取消下载")
                throw error
            } catch (error: Exception) {
                if (token == generation) mutable.value = HarmonyCatalogDeliveryState(error = error.message ?: "下载失败")
            } finally {
                if (token == generation) mutable.update { it.copy(busy = false) }
            }
        }
    }

    fun install(replace: Boolean) {
        val apk = state.value.info ?: return
        val connection = target ?: return
        if (!state.value.busy) installation.submit(apk, replace, connection)
    }

    fun confirm(accepted: Boolean) { installation.confirm(accepted) }
    fun cancelDownload() {
        if (!state.value.busy) return
        generation++
        job?.cancel()
        job = null
        target = null
        mutable.value = HarmonyCatalogDeliveryState(message = "已取消下载")
    }
    fun cancelInstall() { installation.cancel() }
    fun dismissPending() {
        cancelDownload()
        installation.dismissPending()
    }

    fun clear() {
        generation++
        cancelDownload()
        installation.clear()
        target = null
        mutable.value = HarmonyCatalogDeliveryState()
    }
}
