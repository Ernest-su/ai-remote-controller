package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject

fun AppControlController(scope: CoroutineScope, runtime: RuntimeConnection): AppControlController =
    AppControlController(scope, AppControlConnection {
        val target = runtime.transferTarget()
        object : AppControlTarget {
            override fun checkCurrent() = runtime.checkTransferTarget(target)
            override suspend fun request(tool: String, arguments: JsonObject): String =
                runtime.requestAt(target, tool, arguments)

            override suspend fun approve(arguments: JsonObject): String =
                runtime.approveAppControlAt(target, arguments)
        }
    })
