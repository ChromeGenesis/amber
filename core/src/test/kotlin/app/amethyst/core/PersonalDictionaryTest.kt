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
    fun `a first correction is a hint, the same correction again promotes it to a replacement`() {
        val learned = PersonalDictionary.learn(
            "Please check the thread mom dashboard today.",
            "Please check the Trademum Insight dashboard today.",
        )
        assertEquals(listOf("thread mom" to "Trademum Insight"), learned)
        val once = PersonalDictionary.withLearned(emptyList(), learned, now = 1_000L)
        assertEquals(
            listOf(DictionaryEntry("Trademum Insight", listOf("thread mom"), correct = false, learned = true, times = 1, lastSeen = 1_000L)),
            once,
        )
        // A hint never replaces by itself; the cleanup model may use it from context.
        assertEquals("Call thread mom please", PersonalDictionary.apply("Call thread mom please", once))
        val twice = PersonalDictionary.withLearned(once, learned, now = 2_000L)
        assertEquals(
            listOf(DictionaryEntry("Trademum Insight", listOf("thread mom"), correct = true, learned = true, times = 2, lastSeen = 2_000L)),
            twice,
        )
        assertEquals("Call Trademum Insight please", PersonalDictionary.apply("Call thread mom please", twice))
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
    fun `grammar swaps and wording changes never learn`() {
        // Common words on both sides: grammar, not vocabulary.
        assertTrue(PersonalDictionary.learn("put it over their now", "put it over there now").isEmpty())
        assertTrue(PersonalDictionary.learn("send it to Anna today", "send it too Anna today").isEmpty())
        // A distant spelling is a rewording, not a mishearing.
        assertTrue(PersonalDictionary.learn("please forward the note today", "please send the note today").isEmpty())
        assertTrue(PersonalDictionary.learn("forward the invoice please", "send the invoice please").isEmpty())
    }

    @Test
    fun `a learned correction joins an existing term, and undo takes its heard form back out`() {
        val entries = PersonalDictionary.withLearned(
            listOf(DictionaryEntry("Trademum Insight")),
            listOf("thread mom" to "Trademum Insight", "AMBA" to "Amber"),
            now = 1_000L,
        )
        // Joined as a hint first: the hand-made term keeps its own correct flag.
        assertEquals(
            DictionaryEntry("Trademum Insight", listOf("thread mom"), correct = false, learned = true, times = 1, lastSeen = 1_000L),
            entries.first { it.term == "Trademum Insight" },
        )
        val undone = PersonalDictionary.withoutHeard(entries, listOf("thread mom"))
        assertEquals(
            DictionaryEntry("Trademum Insight", emptyList(), correct = false, learned = true, times = 1, lastSeen = 1_000L),
            undone.first { it.term == "Trademum Insight" },
        )
        assertTrue(PersonalDictionary.containsHeard("call Thread Mom now", "thread mom"))
        assertFalse(PersonalDictionary.containsHeard("nothing here", "thread mom"))
    }

    @Test
    fun `learned entries are capped and stale candidates decay, hand-made entries never do`() {
        val many = (1..60).map { DictionaryEntry("Term$it", listOf("heard$it"), learned = true, times = 1, lastSeen = 5_000L) }
        val capped = PersonalDictionary.withLearned(many, emptyList(), now = 6_000L)
        assertEquals(PersonalDictionary.MAX_LEARNED, capped.size)
        val stale = listOf(
            DictionaryEntry("Old", listOf("oold"), learned = true, times = 1, lastSeen = 1L),
            DictionaryEntry("HandMade", listOf("handmade"), correct = false, lastSeen = 1L),
            DictionaryEntry("Promoted", listOf("promooted"), correct = true, learned = true, times = 2, lastSeen = 1L),
        )
        val after = PersonalDictionary.withLearned(stale, emptyList(), now = PersonalDictionary.CANDIDATE_MAX_AGE_MS + 10L)
        assertEquals(listOf("HandMade", "Promoted"), after.map { it.term })
    }
}
