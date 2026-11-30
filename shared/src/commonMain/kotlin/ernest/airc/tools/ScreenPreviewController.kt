package ernest.airc

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

interface ScreenPreviewTarget {
    suspend fun request(tool: String, args: JsonObject): String
    suspend fun read(descriptor: ScreenPreviewDescriptor, onFrame: (ScreenPreviewFrame) -> Unit)
}

class ScreenPreviewController(
    private val scope: CoroutineScope,
    private val captureTarget: () -> ScreenPreviewTarget,
) {
    private val mutable = MutableStateFlow(ScreenPreviewState())
    val state = mutable.asStateFlow()
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = RemoteInputLock()
    private var generation = 0L
    private fun update(token: Long, transform: (ScreenPreviewState) -> ScreenPreviewState) = lock.withLock { if(token == generation) mutable.update(transform) }
    private var job: Job? = null
    fun start(intervalMs: Int, available: Boolean): Boolean = lock.withLock {
        if (!available || job != null || intervalMs !in 500..5000) return@withLock false
        val target = try {
            captureTarget()
        } catch (error: Exception) {
            mutable.value = ScreenPreviewState(error = error.message ?: "请先连接设备")
            return@withLock false
        }
        val token = ++generation
        mutable.value = ScreenPreviewState(running = true)
        val next = scope.launch(start = CoroutineStart.LAZY) {
            var descriptor: ScreenPreviewDescriptor? = null
            try {
                val ticket = withContext(NonCancellable) {
                    withTimeout(5_000) {
                        val result = target.request("screen.preview_start", buildJsonObject {
                            put("intervalMs", intervalMs)
                            put("durationSeconds", 60)
                        })
                        json.decodeFromString<ScreenPreviewDescriptor>(result).also { descriptor = it }
                    }
                }
                currentCoroutineContext().ensureActive()
                target.read(ticket) { frame -> update(token) { it.copy(frame = frame) } }
                update(token) { it.copy(message = "预览已结束；可手动重新开始。") }
            } catch (_: TimeoutCancellationException) {
                update(token) { it.copy(error = "屏幕预览请求超时") }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                update(token) { it.copy(error = error.message ?: "屏幕预览失败") }
            } finally {
                val id = descriptor?.id
                if (id != null) withContext(NonCancellable) {
                    withTimeoutOrNull(5_000) {
                        runCatching { target.request("screen.preview_stop", buildJsonObject { put("id", id) }) }
                    }
                }
            }
        }
        job = next
        next.invokeOnCompletion {
            lock.withLock {
                if (job === next) {
                    job = null
                    mutable.update { it.copy(running = false, stopping = false) }
                }
            }
        }
        next.start()
    }

    fun stop() { lock.withLock { generation++; job?.cancel(); mutable.update { it.copy(running = false, stopping = job?.isCompleted == false, message = "预览已停止。") } } }
    fun clear() { lock.withLock { generation++; job?.cancel(); mutable.value = ScreenPreviewState(stopping = job?.isCompleted == false) } }
}
