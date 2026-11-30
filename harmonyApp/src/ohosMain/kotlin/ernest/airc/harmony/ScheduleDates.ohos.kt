package ernest.airc

import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** UTC is used solely as a calendar offset to calculate the target's local date. */
@OptIn(ExperimentalTime::class)
actual fun nextScheduleOnceTime(time: String, targetLocalTime: String, elapsedSeconds: Long): String? = runCatching {
    fun calendarInstant(dateTime: String): Instant {
        val iso = dateTime.replace(' ', 'T')
        return Instant.parse(if (iso.length == 16) "$iso:00Z" else "${iso}Z")
    }

    val now = calendarInstant(targetLocalTime) + elapsedSeconds.coerceAtLeast(0).seconds
    val today = calendarInstant("${now.toString().substringBefore('T')}T$time")
    val next = if (today > now) today else today + 1.days
    next.toString().take(16).replace('T', ' ')
}.getOrNull()
