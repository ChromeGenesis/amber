package app.amethyst.core

import app.amethyst.core.text.DictionaryEntry
import app.amethyst.core.text.PersonalDictionary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PersonalDictionaryTest {

    @Test
    fun `a hint lists the terms once, never a wrong form`() {
        val entries = listOf(
            DictionaryEntry("Trademum Insight", heard = listOf("Threadmom")),
            DictionaryEntry("Groq"),
            DictionaryEntry("trademum insight"),
            DictionaryEntry("  "),
        )
        assertEquals("Trademum Insight, Groq", PersonalDictionary.hint(entries))
        assertNull(PersonalDictionary.hint(emptyList()))
    }

    @Test
    fun `the prompt names the terms and the forms the recognizer writes`() {
        val block = PersonalDictionary.promptBlock(
            listOf(DictionaryEntry("Trademum Insight", heard = listOf("Threadmom", "statement inside"))),
        )!!
        assertTrue("Trademum Insight" in block)
        assertTrue(block.contains("Threadmom"))
        assertNull(PersonalDictionary.promptBlock(listOf(DictionaryEntry(" "))))
    }

    @Test
    fun `a correction replaces whole words in any capitalization and keeps the term`() {
        val entries = listOf(DictionaryEntry("Trademum Insight", heard = listOf("Threadmom"), correct = true))
        assertEquals(
            "Wir öffnen Trademum Insight heute.",
            PersonalDictionary.apply("Wir öffnen THREADMOM heute.", entries),
        )
        // A longer wrong form wins over a shorter one that starts the same way.
        val longest = listOf(
            DictionaryEntry("Trademum Insight", heard = listOf("thread"), correct = true),
            DictionaryEntry("Trademum", heard = listOf("thread mom"), correct = true),
        )
        assertEquals("Trademum heute", PersonalDictionary.apply("thread mom heute", longest))
    }

    @Test
    fun `a correction matches a capitalization the recognizer chose, umlauts included`() {
        val entries = listOf(DictionaryEntry("Öffnungszeiten", heard = listOf("öffnungs zeiten"), correct = true))
        assertEquals("Öffnungszeiten", PersonalDictionary.apply("ÖFFNUNGS ZEITEN", entries))
    }

    @Test
    fun `a correction does not touch a piece of a longer word or a contraction`() {
        val entries = listOf(
            DictionaryEntry("Thread", heard = listOf("thread"), correct = true),
            DictionaryEntry("Done", heard = listOf("don"), correct = true),
        )
        assertEquals("threads and don't stay", PersonalDictionary.apply("threads and don't stay", entries))
    }

    @Test
    fun `a replacement is never matched again, and a hint never replaces`() {
        val chained = listOf(
            DictionaryEntry("Claude Code", heard = listOf("cloud code"), correct = true),
            DictionaryEntry("X", heard = listOf("Claude Code"), correct = true),
        )
        assertEquals("Claude Code", PersonalDictionary.apply("cloud code", chained))
        val hint = listOf(DictionaryEntry("Trademum Insight", heard = listOf("Threadmom")))
        assertEquals("Threadmom", PersonalDictionary.apply("Threadmom", hint))
    }

    @Test
    fun `stored entries are trimmed, bounded and merged by term`() {
        val long = "x".repeat(PersonalDictionary.MAX_CHARS + 5)
        val entries = listOf(
            DictionaryEntry(" Trademum ", heard = listOf(" Threadmom ")),
            DictionaryEntry("trademum", heard = listOf("threadmom", "Threadmom")),
            DictionaryEntry(" "),
            DictionaryEntry(long),
        )
        val saved = PersonalDictionary.sanitized(entries)
        assertEquals(2, saved.size)
        assertEquals("Trademum", saved[0].term)
        assertEquals(listOf("Threadmom"), saved[0].heard)
        assertEquals(PersonalDictionary.MAX_CHARS, saved[1].term.length)
    }

    @Test
    fun `a duplicate term is found case-insensitively, but not against itself`() {
        val entries = listOf(DictionaryEntry("Trademum"), DictionaryEntry("Groq"))
        assertTrue(PersonalDictionary.taken(entries, "trademum", editing = null))
        assertFalse(PersonalDictionary.taken(entries, "Trademum", editing = 0))
        assertFalse(PersonalDictionary.taken(entries, "New", editing = null))
    }

    @Test
    fun `a word corrected in the field is learned as an exact replacement`() {
        val learned = PersonalDictionary.learn(
            "Please check the thread mom dashboard today.",
            "Please check the Trademum Insight dashboard today.",
        )
        assertEquals(listOf("thread mom" to "Trademum Insight"), learned)
        val entries = PersonalDictionary.withLearned(emptyList(), learned)
        assertEquals(
            listOf(DictionaryEntry("Trademum Insight", listOf("thread mom"), correct = true)),
            entries,
        )
        assertEquals("Call Trademum Insight please", PersonalDictionary.apply("Call thread mom please", entries))
    }

    @Test
    fun `typing more, deleting and rewriting teach nothing, and numbers or negations never learn`() {
        assertTrue(PersonalDictionary.learn("hello world", "hello world today").isEmpty())
        assertTrue(PersonalDictionary.learn("hello brave world", "hello world").isEmpty())
        assertTrue(
            PersonalDictionary.learn("one two three four five six", "completely different sentence here now today yes").isEmpty(),
        )
        assertTrue(PersonalDictionary.learn("meet at three", "meet at four").isEmpty())
        assertTrue(PersonalDictionary.learn("das ist nicht fertig", "das ist fertig").isEmpty())
    }

    @Test
    fun `a learned correction joins an existing term, and undo takes its heard form back out`() {
        val entries = PersonalDictionary.withLearned(
            listOf(DictionaryEntry("Trademum Insight")),
            listOf("thread mom" to "Trademum Insight", "AMBA" to "Amber"),
        )
        assertEquals(
            DictionaryEntry("Trademum Insight", listOf("thread mom"), correct = true),
            entries.first { it.term == "Trademum Insight" },
        )
        val undone = PersonalDictionary.withoutHeard(entries, listOf("thread mom"))
        assertEquals(
            DictionaryEntry("Trademum Insight", emptyList(), correct = false),
            undone.first { it.term == "Trademum Insight" },
        )
        assertTrue(PersonalDictionary.containsHeard("call Thread Mom now", "thread mom"))
        assertFalse(PersonalDictionary.containsHeard("nothing here", "thread mom"))
    }
}
