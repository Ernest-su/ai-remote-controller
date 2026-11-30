package ernest.airc

/** Edits create a new draft even if the user later types the same text again. */
data class CommandDraft(val text: String = "", private val revision: Long = 0) {
    fun edit(value: String): CommandDraft =
        if (value == text) this else CommandDraft(value, revision + 1)
}
