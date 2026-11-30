package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private fun parseDownloadAddress(value: String): DownloadAddress? {
    if (value.length > 8192) return null
    val url = value.trim().toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    return DownloadAddress(url.pathSegments.lastOrNull()?.takeIf(::validTargetFileName).orEmpty())
}

fun validDownloadUrl(value: String): Boolean = parseDownloadAddress(value) != null

fun UrlDownloadController(
    scope: CoroutineScope,
    runtime: RuntimeConnection? = null,
    approve: (suspend (JsonObject) -> String)? = null,
    request: suspend (String, JsonObject) -> String = { _, _ -> error("No download target") },
): UrlDownloadController = UrlDownloadController(
    scope, ::parseDownloadAddress,
    captureTarget = runtime?.let { connection ->
        {
            val target = connection.transferTarget()
            object : FileActionTarget {
                override fun checkCurrent() = connection.checkTransferTarget(target)
                override suspend fun request(tool: String, args: JsonObject): String =
                    connection.requestAt(target, tool, args)

                override suspend fun approveFile(args: JsonObject): String =
                    connection.approveFileAt(target, args)
            }
        }
    },
    approve = approve,
    request = request,
)
