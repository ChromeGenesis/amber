package app.amethyst.core.text

/**
 * Defaults for the user's own words. The public build starts with no dictionary entries and no
 * freeform cleanup instruction; users add their own names and terms under
 * Settings -> Cleanup -> Personal dictionary.
 */
object PersonalDefaults {

    /** No built-in dictionary entries. */
    val DICTIONARY: List<DictionaryEntry> = emptyList()

    /** No built-in freeform cleanup instructions. */
    val CLEANUP_INSTRUCTION: String? = null
}
