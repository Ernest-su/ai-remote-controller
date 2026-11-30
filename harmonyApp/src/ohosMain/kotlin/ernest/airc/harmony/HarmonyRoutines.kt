package ernest.airc.harmony

import ernest.airc.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

private const val ROUTINES = "routines"
private const val HISTORY = "history"

internal class HarmonyRoutines(private val scope: CoroutineScope) {
    private val mutable = MutableStateFlow<Map<String, List<QuickRoutine>>>(emptyMap())
    val definitions = mutable.asStateFlow()
    private val runtime = MutableStateFlow<QuickRoutineController?>(null)
    val controller = runtime.asStateFlow()

    suspend fun load() {
        if (runtime.value != null) return
        val definitions = read<Map<String, List<QuickRoutine>>>(ROUTINES).orEmpty()
        val history = read<List<RoutineExecution>>(HISTORY).orEmpty()
        mutable.value = definitions.mapValues { (_, routines) -> routines.filter(QuickRoutine::valid).distinctBy { it.id }.take(20) }
        runtime.value = QuickRoutineController(
            scope, HarmonyTransport, initialHistory = history,
            onHistoryChanged = { results -> dispatch(HISTORY, "file-routine-save", Json.encodeToString(results)) },
            conditionMet = ::conditionMet,
        )
    }

    private suspend fun conditionMet(step: RoutineStep, output: String): Boolean {
        val data = Json.parseToJsonElement(output).jsonObject
        return when (step.type) {
            "wait_app" -> data["packageName"]?.jsonPrimitive?.contentOrNull == step.value
            "wait_playing" -> data["sessions"]?.jsonArray?.any {
                it.jsonObject["active"]?.jsonPrimitive?.booleanOrNull == true &&
                    it.jsonObject["state"]?.jsonPrimitive?.intOrNull == 3
            } == true
            "wait_text" -> {
                val xml = data["xml"]?.jsonPrimitive?.content ?: error("未返回可读取的界面树")
                require(xml.length <= 128 * 1024) { "界面树超出上限" }
                val args = buildJsonObject { put("xml", xml); put("query", step.value) }
                HarmonyFileDownloads.call(HarmonyTransport.nextId(), "file-routine-match", args.toString()) == "true"
            }
            else -> error("未知等待条件")
        }
    }

    private suspend inline fun <reified T> read(key: String): T? = try {
        val payload = HarmonyFileDownloads.call(HarmonyTransport.nextId(), "file-routine-read", key)
        if (payload.isBlank()) null else Json.decodeFromString<T>(payload)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    fun save(device: String, routine: QuickRoutine) {
        if (!routine.valid()) return
        val list = mutable.value[device].orEmpty()
        val index = list.indexOfFirst { it.id == routine.id }
        if (index < 0 && list.size >= 20) return
        val updated = if (index < 0) list + routine else list.map { if (it.id == routine.id) routine else it }
        write(device, updated)
    }

    fun remove(device: String, id: String) {
        write(device, mutable.value[device].orEmpty().filterNot { it.id == id })
        runtime.value?.forget(device, id)
    }

    private fun write(device: String, list: List<QuickRoutine>) {
        mutable.value = if (list.isEmpty()) mutable.value - device else mutable.value + (device to list)
        dispatch(ROUTINES, "file-routine-save", Json.encodeToString(mutable.value))
    }
}

@OptIn(ExperimentalUuidApi::class)
internal fun newHarmonyRoutineId(): String = Uuid.random().toString()

@OptIn(ExperimentalTime::class)
internal fun formatHarmonyRoutineTime(value: Long): String = Instant.fromEpochMilliseconds(value).toString()
