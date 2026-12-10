package app.amethyst.core

import app.amethyst.core.insert.FieldText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FieldTextTest {

    @Test
    fun `a shown hint is empty, and typed hint words with the cursor behind them are text`() {
        assertEquals("", FieldText.contents("Nachricht", "Nachricht", showingHint = true, 0, 0))
        assertEquals("", FieldText.contents("Message", "Message", showingHint = false, 0, 0))
        assertEquals("Message", FieldText.contents("Message", "Message", showingHint = false, 7, 7))
        assertEquals("hello", FieldText.contents("hello", "Message", showingHint = false, 5, 5))
    }

    @Test
    fun `a placeholder handed out as text is empty only when nothing offers a cursor on it`() {
        // WhatsApp's empty field on Android 11: "Nachricht", no selection, no offers.
        assertTrue(
            FieldText.placeholderAsText(FieldText.EDIT_TEXT, "Nachricht", null, -1, -1, offersSelection = false, offersCharacterLocation = false),
        )
        assertEquals(
            "",
            FieldText.contents("Nachricht", null, showingHint = false, -1, -1, editorEmpty = true),
        )
        // Real text offers a cursor or character places - never emptied.
        assertFalse(
            FieldText.placeholderAsText(FieldText.EDIT_TEXT, "Nachricht", null, -1, -1, offersSelection = true, offersCharacterLocation = false),
        )
        assertFalse(
            FieldText.placeholderAsText(FieldText.EDIT_TEXT, "Nachricht", null, 0, 0, offersSelection = false, offersCharacterLocation = false),
        )
        // A field of its own kind, or text that is not its named hint, is the field's.
        assertFalse(
            FieldText.placeholderAsText("com.example.Editor", "Nachricht", null, -1, -1, offersSelection = false, offersCharacterLocation = false),
        )
        assertFalse(
            FieldText.placeholderAsText(FieldText.EDIT_TEXT, "real text", "Message", -1, -1, offersSelection = false, offersCharacterLocation = false),
        )
    }
}
