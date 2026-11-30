package ernest.airc

import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@OptIn(ExperimentalTime::class)
internal actual fun formatAppInstallTime(millis: Long): String =
    Instant.fromEpochMilliseconds(millis).toString()
