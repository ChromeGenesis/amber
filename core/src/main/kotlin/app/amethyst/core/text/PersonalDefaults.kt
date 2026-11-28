package app.amethyst.core.text

/**
 * Personal defaults for this fork (ChromeGenesis). Kept as a constant so the user can see
 * and edit the same text in Settings -> Cleanup -> "Addition for every app".
 *
 * Amber's built-in hard rules already cover mechanical cleanup; this addition adds the
 * projects and proper names that a recognizer cannot infer, and the field-aware behavior
 * this build is tuned for. Short enough to leave room for Amber's own rules and examples.
 */
object PersonalDefaults {
    const val CLEANUP_INSTRUCTION: String = """
        This dictation is for the TrademumWeb and Genesis projects. Spell these exactly:
        Trademum Insight, Stats screen, Net P&L, P&L, Morphic card, OpenCode, Groq, Whisper.
        Treat a close-sounding word in context as one of these names when the sentence otherwise
        makes no sense (for example "Threadmom" or "statement inside" -> "Trademum Insight",
        "start screen" -> "Stats screen"). Do not change unfamiliar names to familiar ones
        otherwise, and never add facts or rephrase for style.
    """.trimIndent()
}
