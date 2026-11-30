package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject

fun ScreenPreviewController(scope: CoroutineScope, runtime: RuntimeConnection): ScreenPreviewController =
    ScreenPreviewController(scope) {
        val target = runtime.transferTarget()
        object : ScreenPreviewTarget {
            override suspend fun request(tool: String, args: JsonObject): String =
                runtime.requestAt(target, tool, args)

            override suspend fun read(descriptor: ScreenPreviewDescriptor, onFrame: (ScreenPreviewFrame) -> Unit) {
                runtime.checkTransferTarget(target)
                RuntimePreviewClient().use { client ->
                    client.read(target.host, target.port, descriptor) { frame ->
                        runtime.checkTransferTarget(target)
                        onFrame(frame)
                    }
                }
            }
        }
    }
