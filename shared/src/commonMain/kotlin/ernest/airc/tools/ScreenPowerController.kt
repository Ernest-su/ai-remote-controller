package ernest.airc

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.selects.onTimeout
import kotlinx.serialization.json.*

/** Session-bound last requested physical display mode; never infers Android sleep state. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScreenPowerController(scope: CoroutineScope, targets: Flow<MediaControlTarget?>,
    private val onError: (String) -> Unit) {
    private val mutable = MutableStateFlow<Boolean?>(null)
    val state = mutable.asStateFlow()
    private val mutableBusy = MutableStateFlow(false)
    val busy = mutableBusy.asStateFlow()
    private val foreground = MutableStateFlow(true)
    fun setForeground(active: Boolean) { foreground.value = active }
    private val commands = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    init {
        scope.launch {
            targets.combine(foreground) { target, active -> target.takeIf { active } }.collectLatest { target ->
                mutable.value = null
                mutableBusy.value = false
                while (commands.tryReceive().isSuccess) { }
                if (target == null) return@collectLatest
                suspend fun request(on: Boolean? = null, reportError: Boolean = on != null): Boolean {
                    try {
                        val output = target.request("screen.power", buildJsonObject { if (on != null) put("on", on) })
                        target.checkCurrent()
                        mutable.value = Json.parseToJsonElement(output).jsonObject["on"]?.jsonPrimitive?.boolean
                            ?: error("目标未报告屏幕状态")
                        return true
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) {
                        if (reportError && runCatching { target.checkCurrent() }.isSuccess)
                            onError(error.message ?: "屏幕控制失败")
                        return false
                    }
                }
                request()
                while (currentCoroutineContext().isActive) {
                    val toggle = select<Boolean> { commands.onReceive { true }; onTimeout(3_000) { false } }
                    if (!toggle) request()
                    else {
                        try { if (request(reportError = true)) mutable.value?.let { request(!it) } }
                        finally { mutableBusy.value = false }
                    }
                }
            }
        }
    }
    fun toggle() {
        if (mutable.value == null || mutableBusy.value) return
        mutableBusy.value = true
        commands.trySend(Unit)
    }
}
