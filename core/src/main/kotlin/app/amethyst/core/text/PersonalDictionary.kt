package app.amethyst.core.text

import kotlinx.serialization.Serializable

/**
 * One word of the user's own dictionary.
 *
 * [term] is the spelling the user wants ("Trademum Insight"); it is the one shown in the
 * cleanup prompt and, when a wrong spelling is known, the one a correction produces.
 * [heard] holds spellings the recognizer writes instead ("Threadmom"). [correct] decides what
 * they mean: false - a hint the model may use from context, safe for a form that is also an
 * ordinary phrase; true - an exact replacement, always, only for a spelling the user has
 * really seen wrong.
 */
@Serializable
data class DictionaryEntry(
    val term: String = "",
    val heard: List<String> = emptyList(),
    val correct: Boolean = false,
    /**
     * True when automatic learning created this entry. Learned entries are capped and
     * decay (see [PersonalDictionary.withLearned]); entries made by hand in the
     * dictionary dialog are never capped or decayed.
     */
    val learned: Boolean = false,
    /** How often this correction was made in the field; promotion to [correct] needs two. */
    val times: Int = 0,
    /** When the correction was last made (epoch ms); 0 for entries made by hand. */
    val lastSeen: Long = 0,
)

/**
 * The personal dictionary: the names and terms a recognizer cannot know, and the wrong
 * spellings the user has actually seen. It does three jobs, in this order:
 *
 * 1. [hint] goes to the speech engine as its biasing prompt, so the term is more likely to be
 *    recognized in the first place - a nudge, not a guarantee.
 * 2. [promptBlock] tells the cleanup model which spellings belong to the user, so it can pick
 *    a close-sounding term from context.
 * 3. [apply] replaces a known wrong spelling exactly, after the cleanup, so a correction that
 *    must hold always holds.
 *
 * The three are deliberately separate. A term is safe on every dictation; a replacement fires
 * without context and must therefore only name a spelling the user has really seen wrong. A
 * short list is better than a long one: it costs prompt space and adds ways to be wrong.
 */
object PersonalDictionary {

    /** More than this is a list to review, not a dictionary a dictation should carry. */
    const val MAX_ENTRIES = 200

    /** The longest a term or a heard form may be, as the dictionary UIs of other apps limit it. */
    const val MAX_CHARS = 60

    /** Whisper's prompt holds about 224 tokens; a term list has to stay well inside it. */
    const val HINT_CHARS = 300

    /** The cleanup prompt can take more than the recognizer, but not a page. */
    const val PROMPT_CHARS = 2_000

    /** The terms of [entries], comma-separated, for a recognition prompt; null when none. */
    fun hint(entries: List<DictionaryEntry>): String? {
        val terms = entries.asSequence()
            .map { it.term.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .toList()
        if (terms.isEmpty()) return null
        val text = StringBuilder()
        for (term in terms) {
            val piece = if (text.isEmpty()) term else ", $term"
            if (text.length + piece.length > HINT_CHARS) break
            text.append(piece)
        }
        return text.toString().takeIf { it.isNotEmpty() }
    }

    /**
     * The dictionary as a line of the cleanup prompt: the terms to spell exactly, with the
     * wrong forms the recognizer has produced, so the model can recognize a close-sounding
     * variant the exact replacement would miss. Null when there is nothing to say.
     */
    fun promptBlock(entries: List<DictionaryEntry>): String? {
        val rows = entries.asSequence()
            .mapNotNull { entry ->
                val term = entry.term.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val heard = heardForms(entry)
                term to heard
            }
            .distinctBy { it.first.lowercase() }
            .toList()
        if (rows.isEmpty()) return null
        val text = StringBuilder(
            "Terms: spell these exactly when the dictation is about them; when a close-sounding " +
                "word plainly means one, correct it to that term.",
        )
        for ((term, heard) in rows) {
            val piece = if (heard.isEmpty()) {
                " $term"
            } else {
                " $term (the recognizer sometimes writes ${heard.joinToString(", ") { "\"$it\"" }})"
            }
            if (text.length + piece.length > PROMPT_CHARS) break
            text.append(piece)
        }
        return text.append('.').toString()
    }

    /**
     * [text] with every known wrong spelling replaced by its term. Whole words, any
     * capitalization, the term's own spelling kept; longer forms first, so "thread mom" wins
     * over "thread"; one pass, so a replacement is never matched again (no chains).
     */
    fun apply(text: String, entries: List<DictionaryEntry>): String {
        val rules = entries.asSequence()
            .filter { it.correct }
            .flatMap { entry ->
                val term = entry.term.trim()
                if (term.isEmpty()) emptySequence()
                else heardForms(entry).asSequence().map { it to term }
            }
            .filter { (heard, term) -> !heard.equals(term, ignoreCase = true) }
            .sortedByDescending { (heard, _) -> heard.length }
            .toList()
        if (rules.isEmpty()) return text
        val pattern = rules.joinToString("|") { (heard, _) -> phrase(heard) }
        val regex = Regex(pattern, RegexOption.IGNORE_CASE)
        return regex.replace(text) { match ->
            // The alternatives are the exact forms, so this finds the one that matched.
            rules.first { (heard, _) -> heard.equals(match.value, ignoreCase = true) }.second
        }
    }

    /**
     * The entries as they should be stored: trimmed, empty ones dropped, terms and heard forms
     * bounded to [MAX_CHARS], repeats and a heard form equal to its term removed, and at most
     * [MAX_ENTRIES] entries. Two entries with the same term are merged, the later heard forms
     * added once.
     */
    fun sanitized(entries: List<DictionaryEntry>): List<DictionaryEntry> {
        val merged = LinkedHashMap<String, DictionaryEntry>()
        for (entry in entries.asSequence().take(MAX_ENTRIES)) {
            val term = entry.term.trim().take(MAX_CHARS).takeIf { it.isNotEmpty() } ?: continue
            val key = term.lowercase()
            val heard = heardForms(entry)
            val old = merged[key]
            merged[key] = DictionaryEntry(
                term = old?.term ?: term,
                heard = (old?.heard.orEmpty() + heard).distinctBy { it.lowercase() },
                correct = old?.correct == true || entry.correct,
                learned = old?.learned == true || entry.learned,
                times = maxOf(old?.times ?: 0, entry.times),
                lastSeen = maxOf(old?.lastSeen ?: 0L, entry.lastSeen),
            )
        }
        return merged.values.toList()
    }

    // --- Learning from a correction typed after a dictation ------------------------------
    //
    // A word the user replaces in the field right after dictating ("thread mom" ->
    // "Trademum Insight") is a spelling the recognizer really wrote wrong, so it is
    // learned as an exact replacement ([DictionaryEntry.correct]). [learn] is deliberately
    // narrow: word-for-word replacements (one to three words becoming one to three other
    // words) between the words both texts share. Pure typing, deletions and rewrites
    // teach nothing, and neither do numbers or negations - those are meaning, not spelling.

    /**
     * Corrections in [after] against [before], as (heard, preferred) pairs that pass the
     * tightened bar. Learning is deliberately stingy, because a wrong exact replacement
     * fires on every later dictation: a substitution counts only when it looks like a
     * mishearing of the same word - close in spelling, or a capitalised name - never when
     * it is a grammar or wording change between common words. [knownTerms] holds the
     * lower-case terms already in the dictionary; a preferred form among them always
     * counts.
     */
    fun learn(before: String, after: String, knownTerms: Set<String> = emptySet()): List<Pair<String, String>> {
        val a = words(before)
        val b = words(after)
        if (a.isEmpty() || b.isEmpty() || a.size > MAX_LEARN_WORDS || b.size > MAX_LEARN_WORDS) return emptyList()
        val anchors = lcs(a.map { it.lowercase() }, b.map { it.lowercase() })
        val learned = mutableListOf<Pair<String, String>>()
        var changed = 0
        var prevA = 0
        var prevB = 0
        fun segment(untilA: Int, untilB: Int) {
            val gone = a.subList(prevA, untilA)
            val came = b.subList(prevB, untilB)
            if (gone.isEmpty() || came.isEmpty()) return
            changed += gone.size
            if (gone.size > 3 || came.size > 3) return
            if (gone.any(::risky) || came.any(::risky)) return
            val heard = gone.joinToString(" ")
            val preferred = came.joinToString(" ")
            if (heard.length < 3 || heard.equals(preferred, ignoreCase = true)) return
            if (!learnable(gone, came, heard, preferred, prevB, knownTerms)) return
            learned += heard to preferred
        }
        anchors.forEach { (i, j) ->
            segment(i, j)
            prevA = i + 1
            prevB = j + 1
        }
        segment(a.size, b.size)
        // A rewrite, not a correction: many words changed, in a longer text. One to three
        // changed words always count - in a short dictation that is half of it, rightly.
        if (changed > 3 && changed * 5 > a.size * 2) return emptyList()
        return learned
    }

    /**
     * [entries] with corrections the user actually typed merged in, in two stages.
     *
     * Stage one (first sighting): the heard form becomes a hint on its term -
     * [DictionaryEntry.correct] stays false, so the term biases recognition and the
     * cleanup prompt but never replaces text by itself. Stage two (the same heard form
     * corrected again): the entry is promoted to an exact replacement.
     *
     * Hygiene, because an endless append pollutes every later dictation: at most
     * [MAX_LEARNED] learned entries are kept (highest count, then newest first), and an
     * unpromoted candidate not seen for [CANDIDATE_MAX_AGE_MS] is dropped. Entries made
     * by hand are never capped or decayed.
     */
    fun withLearned(
        entries: List<DictionaryEntry>,
        learned: List<Pair<String, String>>,
        now: Long = System.currentTimeMillis(),
    ): List<DictionaryEntry> {
        var next = entries
        for ((heardRaw, preferredRaw) in learned) {
            val heard = heardForms(DictionaryEntry(term = preferredRaw, heard = listOf(heardRaw))).firstOrNull() ?: continue
            val term = preferredRaw.trim().take(MAX_CHARS)
            val at = next.indexOfFirst { it.term.trim().equals(term, ignoreCase = true) }
            next = if (at >= 0) {
                next.toMutableList().apply {
                    val old = this[at]
                    val alreadyHeard = old.heard.any { it.equals(heard, ignoreCase = true) }
                    val times = old.times + 1
                    this[at] = old.copy(
                        heard = (old.heard + heard).distinctBy { it.lowercase() },
                        correct = old.correct || (alreadyHeard && times >= PROMOTE_TIMES),
                        learned = true,
                        times = times,
                        lastSeen = now,
                    )
                }
            } else {
                next + DictionaryEntry(term = term, heard = listOf(heard), correct = false, learned = true, times = 1, lastSeen = now)
            }
        }
        return sanitized(hygiene(next, now))
    }

    /** Learned entries inside their cap and unpromoted candidates inside their age. */
    private fun hygiene(entries: List<DictionaryEntry>, now: Long): List<DictionaryEntry> {
        val fresh = entries.filterNot { entry ->
            entry.learned && !entry.correct && entry.times < PROMOTE_TIMES &&
                entry.lastSeen > 0 && now - entry.lastSeen > CANDIDATE_MAX_AGE_MS
        }
        val learnedKept = fresh.filter { it.learned }
            .sortedWith(compareByDescending<DictionaryEntry> { it.times }.thenByDescending { it.lastSeen })
            .take(MAX_LEARNED)
            .toSet()
        return fresh.filter { !it.learned || it in learnedKept }
    }

    /** Learned entries kept at most; a longer learned list starts flipping words wrongly. */
    const val MAX_LEARNED = 50

    /** Sightings of the same correction before it becomes an exact replacement. */
    const val PROMOTE_TIMES = 2

    /** An unpromoted candidate older than this (90 days) is dropped instead of kept forever. */
    const val CANDIDATE_MAX_AGE_MS = 90L * 24 * 60 * 60 * 1000

    /** [entries] with the given heard forms taken back out (the undo of a learned batch). */
    fun withoutHeard(entries: List<DictionaryEntry>, heardPhrases: Collection<String>): List<DictionaryEntry> {
        val drop = heardPhrases.map { it.lowercase() }.toSet()
        return entries.map { entry ->
            val kept = entry.heard.filterNot { it.lowercase() in drop }
            entry.copy(heard = kept, correct = entry.correct && kept.isNotEmpty())
        }
    }

    /** Whether [text] still contains what was [heard] - the field-edit watcher asks this of its fragment. */
    fun containsHeard(text: String, heard: String): Boolean {
        if (heard.isBlank()) return false
        return Regex(phrase(heard), RegexOption.IGNORE_CASE).containsMatchIn(text)
    }

    /**
     * Whether one substitution segment looks like a mishearing rather than an edit of
     * wording. A capitalised name (or a term already in the dictionary) may change word
     * count freely - "thread mom" heard for "Trademum Insight". Anything else must keep
     * the word count, stay within a small spelling distance, and stay clear of common
     * words: "their" corrected to "there" is grammar, not vocabulary, and must never
     * become a standing rule.
     */
    private fun learnable(
        gone: List<String>,
        came: List<String>,
        heard: String,
        preferred: String,
        segmentStartInAfter: Int,
        knownTerms: Set<String>,
    ): Boolean {
        if (preferred.lowercase() in knownTerms) return true
        val proper = came.withIndex().any { (i, token) ->
            token.firstOrNull()?.isUpperCase() == true && (i > 0 || segmentStartInAfter > 0)
        }
        if (proper) return true
        if (gone.size != came.size) return false
        if (gone.size == 1 && heard.lowercase() in COMMON_WORDS) return false
        if (gone.all { it.lowercase() in COMMON_WORDS }) return false
        val distance = editDistance(heard.lowercase().replace(" ", ""), preferred.lowercase().replace(" ", ""))
        val limit = if (gone.size == 1) 2 else 3
        return distance <= limit
    }

    /** Levenshtein distance, for the close-in-spelling test in [learnable]. */
    private fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        var prev = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val cur = IntArray(b.length + 1)
            cur[0] = i + 1
            for (j in b.indices) {
                cur[j + 1] = minOf(
                    cur[j] + 1,
                    prev[j + 1] + 1,
                    prev[j] + if (a[i] == b[j]) 0 else 1,
                )
            }
            prev = cur
        }
        return prev[b.length]
    }

    /**
     * Everyday words whose correction is grammar or wording, never vocabulary. A
     * substitution between two of these ("their" to "there", "to" corrected in spelling)
     * must never be learned, in either direction.
     */
    private val COMMON_WORDS = setOf(
        "the", "a", "an", "and", "or", "but", "if", "when", "while", "it", "its", "this", "that", "these", "those",
        "there", "their", "they", "them", "he", "she", "his", "her", "hers", "him", "we", "our", "us", "you", "your",
        "yours", "me", "my", "mine", "i", "to", "too", "of", "in", "on", "at", "by", "for", "with", "from", "into",
        "was", "is", "are", "were", "be", "been", "being", "have", "has", "had", "do", "does", "did", "done",
        "will", "would", "can", "could", "should", "may", "might", "must", "shall", "please", "thanks", "thank",
        "yes", "now", "then", "than", "as", "so", "very", "just", "also", "only", "even", "still", "already",
        "der", "die", "das", "den", "dem", "des", "ein", "eine", "einer", "einem", "einen", "und", "oder", "aber",
        "wenn", "als", "wie", "so", "auch", "nur", "noch", "schon", "sehr", "mehr", "viel", "viele", "wird", "werden",
        "ist", "sind", "war", "waren", "hat", "haben", "wurde", "wurden", "nicht", "kein", "auch", "beim", "vom", "zum", "zur",
    )

    /** Words never learned from or to: digits, number words and negations are meaning, not spelling. */
    private fun risky(word: String): Boolean {
        val w = word.lowercase()
        return w.any(Char::isDigit) || w in RISKY_WORDS || CleanupGuard.numberWord(w.trimEnd('…', '.', ',')) != null
    }

    private val RISKY_WORDS = setOf(
        "nicht", "kein", "keine", "keinen", "keinem", "keiner", "keines", "nie", "niemals", "ohne", "nichts",
        "weder", "not", "no", "never", "without", "nothing", "none", "cannot", "n't",
    )

    private const val MAX_LEARN_WORDS = 2_000

    private val WORD = Regex("[\\p{L}\\p{N}]+(?:['’\\-][\\p{L}\\p{N}]+)*")

    private fun words(text: String): List<String> = WORD.findAll(text).map { it.value }.toList()

    /** Word pairs (index in [a], index in [b]) of a longest common subsequence. */
    private fun lcs(a: List<String>, b: List<String>): List<Pair<Int, Int>> {
        val dp = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) {
            for (j in b.indices.reversed()) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val pairs = mutableListOf<Pair<Int, Int>>()
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            when {
                a[i] == b[j] -> {
                    pairs += i to j
                    i++
                    j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> i++
                else -> j++
            }
        }
        return pairs
    }

    /** [term] already taken by another entry (case-insensitive), for the editor's check. */
    fun taken(entries: List<DictionaryEntry>, term: String, editing: Int?): Boolean {
        val wanted = term.trim().lowercase()
        if (wanted.isEmpty()) return false
        return entries.withIndex().any { (index, entry) ->
            index != editing && entry.term.trim().lowercase() == wanted
        }
    }

    private fun heardForms(entry: DictionaryEntry): List<String> = entry.heard.asSequence()
        .map { it.trim().take(MAX_CHARS) }
        .filter { it.isNotEmpty() && !it.equals(entry.term.trim(), ignoreCase = true) }
        .distinctBy { it.lowercase() }
        .toList()

    /** A whole phrase, not a piece of a longer word; "don" does not touch "don't". */
    private fun phrase(text: String): String =
        "(?<![\\p{L}\\p{N}'’])" + Regex.escape(text) + "(?![\\p{L}\\p{N}'’])"
}
