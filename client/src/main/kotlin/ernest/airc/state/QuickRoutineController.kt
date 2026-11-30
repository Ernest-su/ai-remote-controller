package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject

fun QuickRoutineController(
    scope: CoroutineScope,
    runtime: RuntimeConnection,
    initialHistory: List<RoutineExecution> = emptyList(),
    onHistoryChanged: (List<RoutineExecution>) -> Unit = {},
): QuickRoutineController {
    val historyLock = Any()
    return QuickRoutineController(
        scope, runtimeFileBrowserConnection(runtime), initialHistory, onHistoryChanged,
        withHistoryLock = { action -> synchronized(historyLock, action) },
        conditionMet = ::routineConditionMet,
    )
}

fun QuickRoutineController(
    scope: CoroutineScope,
    initialHistory: List<RoutineExecution> = emptyList(),
    onHistoryChanged: (List<RoutineExecution>) -> Unit = {},
    request: suspend (String, JsonObject) -> String,
): QuickRoutineController {
    val historyLock = Any()
    return QuickRoutineController(
        scope, initialHistory = initialHistory, onHistoryChanged = onHistoryChanged,
        withHistoryLock = { action -> synchronized(historyLock, action) },
        conditionMet = ::routineConditionMet, request = request,
    )
}
