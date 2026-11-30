package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject

class RemoteKeyController(
    scope: CoroutineScope,
    writer: () -> (suspend (String, JsonObject) -> String),
    onError: (String) -> Unit = {},
) : RemoteKeySender by RemoteKeySessionController(scope, writer, JvmRemoteKeyLock(), onError) {
    constructor(scope: CoroutineScope, runtime: RuntimeConnection, onError: (String) -> Unit = {}) :
        this(scope, runtime::toolWriter, onError)
}

private class JvmRemoteKeyLock : RemoteKeyLock {
    private val monitor = Any()

    override fun <T> locked(action: () -> T): T = synchronized(monitor, action)
}
