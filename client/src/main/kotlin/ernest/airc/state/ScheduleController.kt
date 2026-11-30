package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.map

fun ScheduleController(scope: CoroutineScope, runtime: RuntimeConnection): ScheduleController =
    ScheduleController(scope, object : ScheduleConnection {
        override val sessionKey: String? get() = runtime.session.value?.let(::sessionIdentity)
        override val sessions = runtime.session.map { it?.let(::sessionIdentity) }
        override fun scheduleWriter() = runtime.commandWriter()
    })

private fun sessionIdentity(session: RuntimeSession): String = "${session.deviceId}:${session.generation}"
