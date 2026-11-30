package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject

fun AppManagementController(scope: CoroutineScope, runtime: RuntimeConnection): AppManagementController =
    AppManagementController(scope, AppManagementConnection {
        val target = runtime.transferTarget()
        object : AppManagementTarget {
            override fun checkCurrent() = runtime.checkTransferTarget(target)
            override suspend fun request(tool: String, arguments: JsonObject): String =
                runtime.requestAt(target, tool, arguments)

            override suspend fun approveUninstall(arguments: JsonObject): String =
                runtime.approveAppAt(target, arguments)
        }
    })
