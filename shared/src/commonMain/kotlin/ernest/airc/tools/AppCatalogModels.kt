package ernest.airc

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@Serializable
data class AppCatalog(val name: String, val categories: List<CatalogCategory>)
@Serializable
data class CatalogCategory(val name: String, val apps: List<CatalogApp>)
@Serializable
data class CatalogApp(val name: String, val packageName: String, val versionName: String,
    val versionCode: Long, val sizeBytes: Long, val icon: String, val description: String,
    val minSdk: Int, val abis: List<String>, val url: String, val sha256: String? = null)

fun validateAppCatalog(content: String, resolve: (String) -> String): AppCatalog {
    require(content.encodeToByteArray().size <= 2 * 1024 * 1024) { "应用列表超过 2 MB" }
    val catalog = try { Json { ignoreUnknownKeys = true }.decodeFromString<AppCatalog>(content.removePrefix("\uFEFF")) }
    catch (_: SerializationException) { error("应用列表 JSON 格式无效，或缺少必填字段") }
    require(catalog.name.isNotBlank() && catalog.categories.size <= 100) { "列表名称为空或分类超过 100 个" }
    require(catalog.categories.sumOf { it.apps.size } <= 5000) { "应用列表最多包含 5000 个应用" }
    return catalog.copy(categories = catalog.categories.map { category ->
        require(category.name.isNotBlank()) { "分类名称不能为空" }
        category.copy(apps = category.apps.map { app ->
            require(app.name.isNotBlank() && app.packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"))) { "应用名称或包名无效" }
            require(app.versionName.isNotBlank() && app.versionCode >= 0 && app.sizeBytes in 1..4L*1024*1024*1024 && app.minSdk >= 1) { "应用版本、大小或最低 Android API 无效" }
            require(app.abis.isNotEmpty() && app.abis.all { it in setOf("armv7", "arm64", "armeabi-v7a", "arm64-v8a", "x86", "x86_64", "universal") }) { "应用适用架构无效" }
            require(app.sha256 == null || app.sha256.matches(Regex("[a-fA-F0-9]{64}"))) { "APK SHA-256 无效" }
            app.copy(url = resolve(app.url), icon = resolve(app.icon), sha256 = app.sha256?.lowercase())
        })
    })
}

fun catalogAbis(abis: List<String>): Set<String> = abis.map { abi ->
    when (abi) {
        "armv7" -> "armeabi-v7a"
        "arm64" -> "arm64-v8a"
        else -> abi
    }
}.toSet()
