package ernest.airc

import kotlin.time.TimeSource

const val REMOTE_FEEDBACK_VISIBLE_MS = 5_000L

private val feedbackClockOrigin = TimeSource.Monotonic.markNow()
private fun feedbackTimeNanos(): Long = feedbackClockOrigin.elapsedNow().inWholeNanoseconds

enum class FeedbackPhase(val label: String, val fallback: String) {
    THINKING("执行状态 · 思考中", "思考中…"),
    TOOL("执行状态 · 调用工具", "调用工具中…"),
    COMPLETE("执行结果", "执行完成"),
    ERROR("执行失败", "执行失败"),
}

data class RemoteFeedback(
    val phase: FeedbackPhase = FeedbackPhase.COMPLETE,
    val text: String = "",
    val revision: Long = 0L,
    val updatedAtNanos: Long = feedbackTimeNanos(),
) {
    fun remainingVisibleMillis(nowNanos: Long = feedbackTimeNanos()): Long =
        if (text.isBlank()) 0L else (REMOTE_FEEDBACK_VISIBLE_MS -
            ((nowNanos - updatedAtNanos) / 1_000_000L).coerceAtLeast(0L)).coerceAtLeast(0L)

    fun updated(phase: FeedbackPhase, text: String = ""): RemoteFeedback =
        copy(phase = phase, text = text.ifBlank { phase.fallback }, revision = revision + 1L, updatedAtNanos = feedbackTimeNanos())
}

fun RemoteFeedback.commandSummary(submitting: Boolean): String = if (text.isBlank()) "" else {
    val detail = when {
        phase == FeedbackPhase.ERROR -> text
        submitting -> "请等待指令执行"
        else -> "可展开查看操作详情"
    }
    "${phase.label}：$detail"
}

fun progressPhase(phase: String): FeedbackPhase? = when (phase) {
    "thinking", "planning" -> FeedbackPhase.THINKING
    "tool" -> FeedbackPhase.TOOL
    else -> null
}

/** Completion is shown by page state; snackbars only surface new errors absent from that page. */
fun RemoteFeedback.snackbarMessage(lastSeenRevision: Long, inlineText: String? = null): String? =
    text.takeIf { revision > lastSeenRevision && phase == FeedbackPhase.ERROR && it.isNotBlank() && it != inlineText }
