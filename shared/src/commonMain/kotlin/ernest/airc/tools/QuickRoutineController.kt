package ernest.airc

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.TimeSource

/** One bounded sequence pinned to its connection. Pausing never resubmits an action. */
@OptIn(ExperimentalTime::class)
class QuickRoutineController(
    private val scope: CoroutineScope,
    private val connection: FileBrowserConnection? = null,
    initialHistory: List<RoutineExecution> = emptyList(),
    private val onHistoryChanged: (List<RoutineExecution>) -> Unit = {},
    private val withHistoryLock: (() -> Unit) -> Unit = { it() },
    private val conditionMet: suspend (RoutineStep, String) -> Boolean,
    private val request: suspend (String, JsonObject) -> String = { _, _ -> error("No routine target") },
) {
    private val mutable = MutableStateFlow(RoutineRunState())
    val state = mutable.asStateFlow()
    private val historyMutable = MutableStateFlow(initialHistory.take(100).map { it.afterRestart() })
    val history = historyMutable.asStateFlow()
    private var job: Job? = null
    private val discarded = mutableSetOf<Pair<String?, String>>()
    fun cancel() { job?.cancel() }
    fun pause() { mutable.update { if (it.busy) it.copy(pauseRequested = true) else it } }
    fun resume() { mutable.update { it.copy(pauseRequested = false, paused = false) } }
    fun forget(deviceId: String, routineId: String? = null) = withHistoryLock {
        discarded += history.value.filter { it.deviceId == deviceId && (routineId == null || it.routine.id == routineId) }.map { it.deviceId to it.routine.id }
        historyMutable.update { list -> list.filterNot { it.deviceId == deviceId && (routineId == null || it.routine.id == routineId) } }
        onHistoryChanged(history.value)
    }
    fun start(routine: QuickRoutine, available: Boolean, deviceId: String? = null, targetName: String? = null): Boolean {
        if (!available || state.value.busy || job?.isActive == true || !routine.valid()) return false
        val target = connection?.let { binding ->
            runCatching { binding.fileBrowserTarget() }.getOrNull() ?: return false
        }
        suspend fun send(tool: String, args: JsonObject): String = target?.request(tool, args) ?: request(tool, args)
        withHistoryLock { discarded.remove(deviceId to routine.id) }
        var execution = RoutineExecution(routine, deviceId, targetName, Clock.System.now().toEpochMilliseconds())
        fun publish(change: (RoutineExecution) -> RoutineExecution) {
            execution = change(execution)
            withHistoryLock {
                if ((deviceId to routine.id) in discarded) return@withHistoryLock
                historyMutable.update { list -> (listOf(execution) + list.filterNot { it.deviceId == deviceId && it.routine.id == routine.id }).take(100) }
                onHistoryChanged(history.value)
            }
        }
        fun finishStep(status: RoutineStepStatus, output: String? = null, error: String? = null) {
            publish { it.copy(steps = it.steps.mapIndexed { i, step -> if (i == state.value.index - 1 && step.status == RoutineStepStatus.RUNNING)
                step.copy(status = status, finishedAt = Clock.System.now().toEpochMilliseconds(), output = output?.take(8192) ?: step.output, error = error?.take(8192)) else step }) }
        }
        mutable.value = RoutineRunState(busy = true, total = routine.steps.size, routineId = routine.id)
        publish { it }
        job = scope.launch {
            suspend fun awaitRunning() {
                ensureActive()
                if (state.value.pauseRequested) {
                    mutable.update { it.copy(paused = true) }
                    publish { it.copy(status = RoutineStatus.PAUSED) }
                    state.first { !it.pauseRequested }
                    ensureActive()
                    mutable.update { it.copy(paused = false) }
                    publish { it.copy(status = RoutineStatus.RUNNING) }
                }
                target?.checkCurrent()
            }
            try {
                // Paused time does not consume the execution budget.
                withTimeout(120000 + 30 * 60 * 1000L) {
                    val started = TimeSource.Monotonic.markNow()
                    fun elapsedNanos() = started.elapsedNow().inWholeNanoseconds
                    var pausedNanos = 0L
                    fun checkBudget() {
                        check((elapsedNanos() - pausedNanos) / 1_000_000 < 120000) { "执行超时，已停止后续步骤。" }
                    }
                    suspend fun checkpoint() {
                        val before = elapsedNanos()
                        awaitRunning()
                        pausedNanos += elapsedNanos() - before
                        checkBudget()
                    }
                    routine.steps.forEachIndexed { index, step ->
                        checkpoint()
                        mutable.update { it.copy(index = index + 1, message = step.description()) }
                        publish { it.copy(steps = it.steps.mapIndexed { i, value -> if (i == index) value.copy(status = RoutineStepStatus.RUNNING, startedAt = Clock.System.now().toEpochMilliseconds()) else value }) }
                        if (step.type.startsWith("wait_")) {
                            var remaining = step.timeoutSeconds * 1000L
                            var lastOutput = ""
                            while (true) {
                                checkpoint()
                                check(remaining > 0) { "等待条件超时：${step.description()}" }
                                val before = elapsedNanos()
                                val tool = when (step.type) { "wait_app" -> "device.foreground"; "wait_text" -> "device.ui_hierarchy"; else -> "media.status" }
                                lastOutput = withTimeout(remaining) {
                                    send(tool, buildJsonObject {})
                                }
                                if (conditionMet(step, lastOutput)) break
                                delay(minOf(500L, remaining))
                                remaining -= ((elapsedNanos() - before) / 1_000_000).coerceAtLeast(1)
                            }
                            finishStep(RoutineStepStatus.SUCCEEDED, lastOutput)
                        } else if (step.type == "wait") {
                            var activeWait = step.value.toLong()
                            while (activeWait > 0) {
                                checkpoint()
                                val before = elapsedNanos()
                                delay(minOf(activeWait, 50))
                                activeWait -= ((elapsedNanos() - before) / 1_000_000).coerceAtLeast(1)
                            }
                            finishStep(RoutineStepStatus.SUCCEEDED)
                        } else {
                            val tool = if (step.type == "app") "apps.open" else "remote.key"
                            val args = buildJsonObject { put(if (step.type == "app") "package" else "key", step.value) }
                            val output = withTimeout(15000) { send(tool, args) }
                            publish { it.copy(steps = it.steps.mapIndexed { i, result -> if (i == index) result.copy(output = output.take(8192)) else result }) }
                            if (step.type == "key") {
                                val reply = Json.parseToJsonElement(output).jsonObject
                                check(reply["operation"]?.jsonPrimitive?.content == "key" && reply["submitted"]?.jsonPrimitive?.booleanOrNull == true && reply["released"]?.jsonPrimitive?.booleanOrNull == true) { "按键提交或释放未确认；已停止后续步骤，请核对电视。" }
                            }
                            finishStep(RoutineStepStatus.SUCCEEDED, output)
                        }
                    }
                    ensureActive()
                    checkBudget()
                    target?.checkCurrent()
                }
                mutable.update { it.copy(message = "步骤已提交，请核对电视实际画面。") }
                publish { it.copy(status = RoutineStatus.SUCCEEDED, finishedAt = Clock.System.now().toEpochMilliseconds()) }
            } catch (e: TimeoutCancellationException) {
                val error = "执行超时，已停止后续步骤；已提交动作不会撤销。"
                finishStep(RoutineStepStatus.INTERRUPTED, error = error)
                mutable.update { it.copy(error = error) }
                publish { it.copy(status = RoutineStatus.FAILED, finishedAt = Clock.System.now().toEpochMilliseconds(), error = error) }
            } catch (e: CancellationException) {
                finishStep(RoutineStepStatus.INTERRUPTED)
                mutable.update { it.copy(message = "已停止后续步骤；已提交动作不会撤销。") }
                publish { it.copy(status = RoutineStatus.STOPPED, finishedAt = Clock.System.now().toEpochMilliseconds()) }
                throw e
            } catch (e: Exception) {
                val error = (e.message ?: "执行失败，已停止后续步骤。").take(8192)
                finishStep(RoutineStepStatus.FAILED, error = error)
                mutable.update { it.copy(error = error) }
                publish { it.copy(status = RoutineStatus.FAILED, finishedAt = Clock.System.now().toEpochMilliseconds(), error = error) }
            } finally { mutable.update { it.copy(busy = false, paused = false, pauseRequested = false) } }
        }
        return true
    }
}
