package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject

fun StorageAnalysisController(
    scope: CoroutineScope,
    runtime: RuntimeConnection,
    request: suspend (String, JsonObject) -> String = { _, _ -> error("No storage analysis target") },
): StorageAnalysisController = StorageAnalysisController(scope, runtimeFileBrowserConnection(runtime), request)
