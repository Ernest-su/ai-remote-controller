package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject

fun VirtualGamepadController(scope: CoroutineScope, runtime: RuntimeConnection): VirtualGamepadController =
    VirtualGamepadController(
        scope,
        request = { _, _ -> error("No gamepad target") },
        targetFactory = {
            val target = runtime.transferTarget()
            object : VirtualGamepadTarget {
                override fun checkCurrent() = runtime.checkTransferTarget(target)
                override suspend fun request(tool: String, arguments: JsonObject): String =
                    runtime.requestAt(target, tool, arguments)
            }
        },
    )
