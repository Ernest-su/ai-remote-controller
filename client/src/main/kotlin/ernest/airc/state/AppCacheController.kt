package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject

fun AppCacheController(scope: CoroutineScope, runtime: RuntimeConnection): AppCacheController =
    AppCacheController(scope, AppCacheConnection {
        val target = runtime.transferTarget()
        object : AppCacheTarget {
            override fun checkCurrent() = runtime.checkTransferTarget(target)
            override suspend fun request(tool: String, arguments: JsonObject): String =
                runtime.requestAt(target, tool, arguments)

            override suspend fun approveCache(arguments: JsonObject): String =
                runtime.approveCacheAt(target, arguments)
        }
    })
