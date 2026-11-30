package ernest.airc

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

fun catalogUrl(value: String): String {
    val url = value.trim().toHttpUrlOrNull() ?: error("请输入有效的 HTTP 或 HTTPS 地址")
    require(url.username.isEmpty() && url.password.isEmpty()) { "地址不能包含用户名或密码" }
    return url.toString()
}

/** Content defines a catalog; neither its host, MIME type nor filename is prescribed. */
fun parseAppCatalog(content: String, source: String?): AppCatalog {
    require(content.toByteArray().size <= 2 * 1024 * 1024) { "应用列表超过 2 MB" }
    val base = source?.let { catalogUrl(it).toHttpUrlOrNull()!! }
    fun resolve(value: String): String {
        require(value.isNotBlank()) { "下载或图标地址不能为空" }
        return catalogUrl(value.toHttpUrlOrNull()?.toString() ?: base?.resolve(value)?.toString() ?: error("二维码内嵌列表必须使用完整的 HTTP 或 HTTPS 地址"))
    }
    return validateAppCatalog(content, ::resolve)
}

fun recentCatalogUrls(recent: List<String>, url: String): List<String> =
    (listOf(catalogUrl(url)) + recent).distinct().take(20)
