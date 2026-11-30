package ernest.airc

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

fun canonicalModelUrl(value: String): String {
    val url = requireNotNull(value.trim().toHttpUrlOrNull()) { "请输入有效的 HTTP(S) API 地址" }
    require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
        "API 地址不能包含凭据、查询参数或片段"
    }
    return url.toString().trimEnd('/')
}

fun ModelProfile.validated(requireModel: Boolean = false): ModelProfile =
    validated(::canonicalModelUrl, requireModel)
