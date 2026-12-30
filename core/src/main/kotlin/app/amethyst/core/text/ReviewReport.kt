package app.amethyst.core.text

/**
 * The review report's wording: a task for a strong model that reads the cleanup's system
 * prompt next to the dictations it processed, finds the recurring mistakes, and says which
 * prompt rule is missing. English like the prompt itself - it is fed to a model, not shown
 * as app text.
 */
object ReviewReport {

    private const val TASK =
        "REVIEW TASK\n\n" +
            "Below is a dictation cleanup system: its system prompt, then dictations it processed. " +
            "Each block shows RAW (raw speech-to-text output) and CLEANED (what the cleanup made of it). " +
            "Find the recurring problems: words changed wrongly, meanings added or lost, corrections missed, punctuation or casing errors, and anything the prompt fails to prevent. " +
            "Group your findings by problem, quote one short example per problem, and end with concrete edits to the system prompt that would fix each group. Do not rewrite the whole prompt."

    /** The report's head: the task, the system prompt as sent, and the block count. */
    fun header(prompt: String, count: Int): String =
        TASK + "\n\n=== SYSTEM PROMPT ===\n\n" + prompt + "\n\n=== DICTATIONS: " + count + " ===\n"

    /** One dictation of the report, numbered from 1 in reading order. */
    fun block(
        n: Int,
        whenText: String,
        engine: String?,
        model: String?,
        status: String,
        raw: String,
        cleaned: String,
        error: String?,
    ): String = buildString {
        append("\n--- ").append(n).append(" | ").append(whenText)
        if (engine != null) append(" | ").append(engine)
        if (model != null) append(" · ").append(model)
        append(" | ").append(status).append("\n")
        if (raw.isNotBlank()) append("RAW: ").append(raw).append("\n")
        if (cleaned.isNotBlank()) append("CLEANED: ").append(cleaned).append("\n")
        if (!error.isNullOrBlank()) append("ERROR: ").append(error).append("\n")
    }

    /** The closing line for dictations still waiting for the network. */
    fun waitingLine(count: Int): String = "\nWaiting dictations not included: " + count + "\n"
}
