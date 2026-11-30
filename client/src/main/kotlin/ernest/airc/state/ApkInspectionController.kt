package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject

fun ApkInspectionController(
    scope: CoroutineScope,
    runtime: RuntimeConnection,
    request: suspend (String, JsonObject) -> String = { _, _ -> error("No APK inspection target") },
): ApkInspectionController = ApkInspectionController(scope, runtimeFileBrowserConnection(runtime), request)
