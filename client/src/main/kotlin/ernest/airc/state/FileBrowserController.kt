package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject

fun FileBrowserController(
    scope: CoroutineScope,
    runtime: RuntimeConnection,
    request: suspend (String, JsonObject) -> String = { _, _ -> error("No file browser target") },
): FileBrowserController = FileBrowserController(scope, runtimeFileBrowserConnection(runtime), request)

internal fun runtimeFileBrowserConnection(runtime: RuntimeConnection) = FileBrowserConnection {
    val target = runtime.transferTarget()
    object : FileBrowserTarget {
        override fun checkCurrent() = runtime.checkTransferTarget(target)
        override suspend fun request(tool: String, args: JsonObject): String =
            runtime.requestAt(target, tool, args)
    }
}
