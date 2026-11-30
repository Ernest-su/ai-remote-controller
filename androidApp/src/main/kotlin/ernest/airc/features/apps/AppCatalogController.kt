package ernest.airc

import android.content.Context
import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.zip.ZipFile

data class DownloadedCatalogApk(val file: File, val sha256: String, val name: String, val packageName: String,
    val versionName: String, val versionCode: Long, val minSdk: Int, val abis: List<String>)
data class AppCatalogState(val address: String = "", val catalog: AppCatalog? = null, val selectedUrl: String? = null,
    val recent: List<String> = emptyList(), val apk: DownloadedCatalogApk? = null,
    val busy: Boolean = false, val bytes: Long = 0, val total: Long? = null, val error: String? = null)

class AppCatalogController(private val context: Context, private val scope: CoroutineScope) : AutoCloseable {
    private val client = CatalogSourceClient()
    private val prefs = context.getSharedPreferences("application-catalogs", Context.MODE_PRIVATE)
    private val history = runCatching { Json.decodeFromString<List<String>>(prefs.getString("recent", "[]")!!).map(::catalogUrl).distinct().take(20) }.getOrDefault(emptyList())
    private val mutable = MutableStateFlow(AppCatalogState(address = history.firstOrNull().orEmpty(), recent = history))
    val state = mutable.asStateFlow()
    private var job: Job? = null
    fun address(value: String) { mutable.update { it.copy(address = value, error = null) } }
    fun error(message: String) { mutable.update { it.copy(error = message) } }
    fun cancel() { job?.cancel() }
    fun scan(value: String) {
        if (state.value.busy) return
        if (!value.trimStart().startsWith("{")) { address(value); load(value); return }
        try {
            val catalog = parseAppCatalog(value, null)
            state.value.apk?.file?.delete()
            mutable.update { it.copy(catalog = catalog, selectedUrl = null, apk = null, error = null) }
        } catch (e: Exception) { error(e.message ?: "二维码应用列表格式无效") }
    }
    fun removeRecent(url: String) {
        val recent = state.value.recent - url
        prefs.edit().putString("recent", Json.encodeToString(recent)).apply()
        mutable.update { it.copy(recent = recent) }
    }
    fun load(value: String = state.value.address, expected: CatalogApp? = null) {
        if (state.value.busy) return
        val url = runCatching { catalogUrl(value) }.getOrElse { error(it.message ?: "地址无效"); return }
        mutable.update { it.copy(address = url, busy = true, error = null, bytes = 0, total = null) }
        job = scope.launch {
            var source: CatalogSource? = null
            try {
                val downloaded = client.download(url, File(context.cacheDir, "app-catalog"), expected != null) { bytes, total -> mutable.update { it.copy(bytes = bytes, total = total) } }
                source = downloaded
                if (downloaded.apk) {
                    val apk = withContext(Dispatchers.IO) { inspect(downloaded) }
                    expected?.let {
                        check(apk.packageName == it.packageName && apk.versionCode == it.versionCode && apk.versionName == it.versionName && apk.file.length() == it.sizeBytes && apk.minSdk == it.minSdk) { "APK 包名、版本、大小或最低 Android 要求与列表不符" }
                        check(catalogAbis(it.abis) == apk.abis.toSet()) { "APK 适用架构与列表不符" }
                        check(it.sha256 == null || it.sha256 == apk.sha256) { "APK SHA-256 与列表不符" }
                    }
                    state.value.apk?.file?.delete()
                    mutable.update { it.copy(apk = apk) }; source = null
                } else {
                    val catalog = withContext(Dispatchers.IO) { parseAppCatalog(downloaded.file.readText(), downloaded.finalUrl) }
                    val recent = recentCatalogUrls(state.value.recent, url)
                    prefs.edit().putString("recent", Json.encodeToString(recent)).apply()
                    state.value.apk?.file?.delete()
                    mutable.update { it.copy(catalog = catalog, selectedUrl = url, recent = recent, apk = null) }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error(e.message ?: "无法读取应用库") }
            finally { source?.file?.delete(); mutable.update { it.copy(busy = false) } }
        }
    }
    @Suppress("DEPRECATION")
    private fun inspect(source: CatalogSource): DownloadedCatalogApk {
        val info = context.packageManager.getPackageArchiveInfo(source.file.absolutePath, 0) ?: kotlin.error("下载内容不是可解析的 APK")
        val application = checkNotNull(info.applicationInfo) { "APK 缺少应用信息" }
        application.sourceDir = source.file.absolutePath; application.publicSourceDir = source.file.absolutePath
        val abis = ZipFile(source.file).use { zip ->
            check(zip.getEntry("AndroidManifest.xml") != null) { "ZIP 不是 APK" }
            check((zip.getEntry("resources.arsc")?.size ?: 0) <= 64L*1024*1024) { "APK 资源过大" }
            zip.entries().asSequence().map { it.name }.filter { it.startsWith("lib/") && it.endsWith(".so") }.mapNotNull { it.split('/').getOrNull(1) }.distinct().toList()
        }.ifEmpty { listOf("universal") }
        return DownloadedCatalogApk(source.file, source.sha256, application.loadLabel(context.packageManager).toString(),
            info.packageName, info.versionName.orEmpty(), if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong(), application.minSdkVersion, abis)
    }
    override fun close() { job?.cancel(); client.close(); state.value.apk?.file?.delete() }
}
