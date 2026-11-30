package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject

fun SystemActionController(
    scope: CoroutineScope,
    runtime: RuntimeConnection,
    beforeSubmit: () -> Unit = {},
): SystemActionController = SystemActionController(
    scope,
    targetForAction = {
        val target = runtime.transferTarget()
        object : SystemActionTarget {
            override fun checkCurrent() = runtime.checkTransferTarget(target)
            override suspend fun request(tool: String, arguments: JsonObject): String =
                runtime.requestAt(target, tool, arguments)
            override suspend fun approveSystem(arguments: JsonObject): String =
                runtime.approveSystemAt(target, arguments)
        }
    },
    beforeSubmit = beforeSubmit,
    lock = object : SystemActionLock {
        private val monitor = Any()
        override fun <T> locked(block: () -> T): T = synchronized(monitor, block)
    },
)
