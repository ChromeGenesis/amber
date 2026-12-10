package app.amethyst.core.text

import kotlinx.serialization.Serializable

/** One voice shortcut: speak [trigger], get [text] inserted exactly as saved. */
@Serializable
data class Snippet(val trigger: String, val text: String)

/**
 * Spoken snippet expansion, after Wispr Flow snippets: the whole dictation is the trigger
 * phrase, and the saved text replaces it word for word - no cleanup, no reformatting, so
 * an email address or a signature lands exactly as written. Matching is on the spoken
 * words only: case, extra spaces and trailing sentence punctuation do not matter, and
 * the slogan inside a longer dictation never expands by accident.
 */
object Snippets {

    private val SPACES = Regex("\\s+")
    private val TRAILING = Regex("[\\s.!?,;]+$")

    /**
     * The snippet text for [dictation], or null when no trigger matches the whole
     * dictation. The longest matching trigger wins, so "my email" never shadows
     * "my email address".
     */
    fun expand(dictation: String, snippets: List<Snippet>): String? {
        val said = normalize(dictation)
        if (said.isEmpty() || snippets.isEmpty()) return null
        return snippets
            .mapNotNull { snippet ->
                val trigger = normalize(snippet.trigger)
                if (trigger.isNotEmpty() && trigger == said && snippet.text.isNotBlank()) {
                    trigger.length to snippet.text
                } else {
                    null
                }
            }
            .maxByOrNull { it.first }
            ?.second
    }

    /** The comparison form: lower-case, single spaces, no trailing sentence punctuation. */
    internal fun normalize(text: String): String =
        text.trim().lowercase().replace(SPACES, " ").replace(TRAILING, "").trim()
}
