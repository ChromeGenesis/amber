package app.amethyst.core

import app.amethyst.core.text.Snippet
import app.amethyst.core.text.Snippets
import app.amethyst.core.text.TranscriptNormalizer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SnippetsTest {

    private val email = Snippet("my email address", "fabi@example.com")
    private val emailShort = Snippet("my email", "wrong@example.com")

    @Test
    fun `the whole dictation is the trigger, saved text comes back as written`() {
        assertEquals("fabi@example.com", Snippets.expand("my email address", listOf(email)))
        assertEquals("fabi@example.com", Snippets.expand("My email address.", listOf(email)))
        assertEquals("fabi@example.com", Snippets.expand("  my   email   address  ", listOf(email)))
    }

    @Test
    fun `the longest trigger wins`() {
        assertEquals("fabi@example.com", Snippets.expand("my email address", listOf(emailShort, email)))
        assertEquals("wrong@example.com", Snippets.expand("my email", listOf(emailShort, email)))
    }

    @Test
    fun `a trigger inside a longer dictation never expands`() {
        assertNull(Snippets.expand("please send my email address to Anna", listOf(email)))
        assertNull(Snippets.expand("my email addresses are long", listOf(email)))
        assertNull(Snippets.expand("", listOf(email)))
        assertNull(Snippets.expand("my email address", emptyList()))
    }

    @Test
    fun `spoken breaks become real breaks and survive without a cleanup`() {
        val text = "first line new line second line new paragraph last part"
        assertEquals("first line\nsecond line\n\nlast part", TranscriptNormalizer.normalize(text))
        assertEquals(
            "erste Zeile\nzweite Zeile",
            TranscriptNormalizer.normalize("erste Zeile neue Zeile zweite Zeile", language = "de"),
        )
    }

    @Test
    fun `the word comma spoken in prose stays a word`() {
        assertEquals(
            "the comma splice error",
            TranscriptNormalizer.normalize("the comma splice error", language = "en"),
        )
    }
}
