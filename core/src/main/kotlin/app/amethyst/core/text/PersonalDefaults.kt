package app.amethyst.core.text

/**
 * Personal defaults for this fork (ChromeGenesis). The dictionary is what the app starts with;
 * it is edited under Settings -> Cleanup -> Personal dictionary, and a fresh install or an old
 * settings file without one gets this list.
 *
 * The old freeform addition carried these names as prose. They live here now, where the user
 * can see and change one word at a time, and where a term can be a hint without becoming a
 * replacement that fires on every dictation.
 */
object PersonalDefaults {

    /** The projects and tools the recognizer cannot know; a hint, never a forced replacement. */
    val DICTIONARY: List<DictionaryEntry> = listOf(
        DictionaryEntry("Trademum"),
        DictionaryEntry("TrademumWeb"),
        DictionaryEntry("Trademum Insight", heard = listOf("Threadmom", "statement inside")),
        DictionaryEntry("Stats screen", heard = listOf("start screen")),
        DictionaryEntry("Net P&L"),
        DictionaryEntry("P&L"),
        DictionaryEntry("Morphic card"),
        DictionaryEntry("OpenCode"),
        DictionaryEntry("Groq"),
        DictionaryEntry("Whisper"),
        DictionaryEntry("Genesis"),
    )

    /**
     * Freeform instructions for every app. None by default: the dictionary names the terms, and
     * the fixed cleanup rules already say how to use them, so there is nothing to repeat here.
     */
    val CLEANUP_INSTRUCTION: String? = null

    /**
     * The prose additions earlier builds stored on first run. [SettingsCodec] clears one of
     * these once, at schema 15, so its glossary can move into [DICTIONARY]; anything the user
     * changed is left alone. Kept only for that comparison.
     */
    internal val LEGACY_CLEANUP_INSTRUCTIONS: Set<String> = setOf(
        """
            This dictation is for the TrademumWeb and Genesis projects. Spell these exactly:
            Trademum Insight, Stats screen, Net P&L, P&L, Morphic card, OpenCode, Groq, Whisper.
            Treat a close-sounding word in context as one of these names when the sentence otherwise
            makes no sense (for example "Threadmom" or "statement inside" -> "Trademum Insight",
            "start screen" -> "Stats screen"). Do not change unfamiliar names to familiar ones
            otherwise, and never add facts or rephrase for style.
        """.trimIndent(),
        """
            When this dictation is about the TrademumWeb or Genesis projects, spell these exactly:
            Trademum, TrademumWeb, Trademum Insight, Stats screen, Net P&L, P&L, Morphic card, OpenCode, Groq, Whisper.
            Treat a close-sounding word in context as one of these names when the sentence otherwise
            makes no sense (for example "Threadmom" or "statement inside" -> "Trademum Insight",
            "start screen" -> "Stats screen"). Do not change unfamiliar names to familiar ones
            otherwise, and never add facts or rephrase for style.
        """.trimIndent(),
    )
}
