package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject

fun MediaControlController(
    scope: CoroutineScope,
    runtime: RuntimeConnection,
    request: suspend (String, JsonObject) -> String = { _, _ -> error("No playback target") },
): MediaControlController = MediaControlController(scope, object : MediaControlConnection {
    override fun target(): MediaControlTarget = RuntimeMediaControlTarget(runtime, runtime.transferTarget())
}, request)

private data class RuntimeMediaControlTarget(
    val runtime: RuntimeConnection,
    val identity: RuntimeTransferTarget,
) : MediaControlTarget {
    override fun checkCurrent() = runtime.checkTransferTarget(identity)
    override suspend fun request(tool: String, arguments: JsonObject): String =
        runtime.requestAt(identity, tool, arguments)
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun RuntimeConnection.homeControlTargets(tool: String): Flow<MediaControlTarget?> =
    session.flatMapLatest { session ->
        flow {
            emit(null)
            // RuntimeConnection exposes the session before connected=true.
            if (session != null && tool in session.tools) {
                connected.first { it }
                val target = runCatching { transferTarget() }.getOrNull()
                if (target != null) emit(RuntimeMediaControlTarget(this@homeControlTargets, target))
            }
        }
    }
