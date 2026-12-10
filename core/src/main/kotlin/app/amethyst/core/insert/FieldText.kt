package app.amethyst.core.insert

/**
 * What a field's accessibility node says about its text, read the way the insertion needs it.
 * Android's node is behind plain values here, so each case is a test.
 *
 * Ported from upstream Amber (EinFabo/amber) 0.36.2, minus the editor-window half: below
 * Android 13 no editor can be asked, and on some phones (WhatsApp's message field on
 * Android 11) the node hands out its placeholder "Nachricht" as if it were text - the
 * dictation would be spliced onto it. [placeholderAsText] tells that case from what the
 * node offers, and only called where no editor answer exists.
 */
object FieldText {

    /** The class name of an editable text field: EditText and its kin, Compose's, Chrome's inputs. */
    const val EDIT_TEXT = "android.widget.EditText"

    /** The framework's plain edit texts; a node of its own kind follows rules of its own. */
    private val PLAIN_EDIT_TEXTS = setOf(
        EDIT_TEXT,
        "android.widget.AutoCompleteTextView",
        "android.widget.MultiAutoCompleteTextView",
    )

    /**
     * The text a field holds, without its placeholder. A field showing its hint reports the
     * hint as its text; most fields say so ([showingHint]). Some only hand out text equal to
     * their [hint]: that counts as empty while the cursor stands at the start (or nowhere),
     * so a field into which someone typed the very words of its hint, cursor behind them,
     * keeps its text. [editorEmpty] - the field's editor holds nothing, told by
     * [placeholderAsText] where it cannot be asked - empties text that could be the
     * placeholder (no other hint named); real text is never overruled.
     */
    fun contents(
        text: CharSequence?,
        hint: CharSequence?,
        showingHint: Boolean,
        selectionStart: Int,
        selectionEnd: Int,
        editorEmpty: Boolean? = null,
    ): String {
        if (showingHint) return ""
        val shown = text?.toString().orEmpty()
        val placeholder = hint?.toString()
        if (editorEmpty == true && (placeholder.isNullOrEmpty() || shown == placeholder)) return ""
        val cursorAtStart = selectionStart <= 0 && selectionEnd <= 0
        return if (!placeholder.isNullOrEmpty() && shown == placeholder && cursorAtStart) "" else shown
    }

    /**
     * Whether a field's node hands out text nothing holds - for [contents]' editorEmpty
     * where no editor can be asked (below Android 13). A plain EditText holding text offers
     * a cursor on it ([offersSelection]) and the places of its characters
     * ([offersCharacterLocation]); a placeholder-only field offers neither and names no
     * other hint. Every sign is needed: text the field really holds must never be
     * written over.
     */
    fun placeholderAsText(
        className: CharSequence?,
        text: CharSequence?,
        hint: CharSequence?,
        selectionStart: Int,
        selectionEnd: Int,
        offersSelection: Boolean,
        offersCharacterLocation: Boolean,
    ): Boolean {
        val shown = text?.toString().orEmpty()
        if (shown.isEmpty() || className?.toString() !in PLAIN_EDIT_TEXTS) return false
        if (!hint.isNullOrEmpty() && hint.toString() != shown) return false
        return selectionStart < 0 && selectionEnd < 0 && !offersSelection && !offersCharacterLocation
    }
}
