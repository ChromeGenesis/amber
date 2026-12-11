package app.amethyst.dictation

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.amethyst.DebugLog
import app.amethyst.core.text.PersonalDictionary

/**
 * Learns the dictionary from corrections typed into a field a dictation went into -
 * the way Wispr Flow does on desktop: the user fixes a misheard word, Amber notices,
 * and the correction is remembered (with a short Undo notification; see LearnedNotifier).
 *
 * How it stays cheap and safe: the watcher is armed by an insertion ([onInserted]) for
 * one app and three minutes - corrections land right after dictating, and a long window
 * only catches later unrelated edits in the same field. Text-changed events for other
 * apps, or after the window,
 * return at once. While armed, the field's text after our own insertion settles becomes
 * the baseline; later edits are diffed against it only after a short quiet spell (the
 * user typing a replacement word by word is one correction, not twenty events). A diff
 * teaches only word-for-word replacements of words the fragment actually held
 * ([PersonalDictionary.learn] rules out numbers, negations, pure typing and rewrites),
 * and the baseline then advances, so a second correction in the same field works too.
 *
 * Nothing is logged with text in it: the log line carries counts only.
 */
class LearnWatcher(
    private val onLearned: (List<Pair<String, String>>) -> Unit,
    private val enabled: () -> Boolean = { true },
) {

    private data class Pending(
        val packageName: String,
        var fragment: String,
        val expiresAt: Long,
        /** The field's text right after the insertion settled; null until it has. */
        var baseline: String? = null,
        /** The newest field text seen; the quiet-spell diff compares it with [baseline]. */
        var latest: String? = null,
    )

    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var pending: Pending? = null

    /**
     * A dictation landed in [packageName]'s field as [fragment]: start watching that field.
     * [baseline] is the field's whole text right after the insertion, read back by the
     * inserter - with it, a correction typed immediately still diffs against the dictated
     * text, not against itself.
     */
    fun onInserted(packageName: String, fragment: String, baseline: String? = null) {
        if (!enabled()) {
            pending = null
            return
        }
        pending = Pending(
            packageName = packageName,
            fragment = fragment,
            expiresAt = SystemClock.elapsedRealtime() + WINDOW_MS,
            baseline = baseline?.takeIf { it.length <= MAX_FIELD_CHARS },
        )
        DebugLog.i(TAG) { "dictionary watch armed for an insertion" }
    }

    /**
     * A text change in some field: [after] is the field's whole text now, [before] what it
     * was before this change (may be null where the app does not say).
     */
    fun onTextChanged(packageName: String, before: String?, after: String?) {
        val watch = pending ?: return
        if (!enabled()) {
            pending = null
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now > watch.expiresAt || packageName != watch.packageName) {
            if (now > watch.expiresAt) pending = null
            return
        }
        val text = after?.takeIf { it.length <= MAX_FIELD_CHARS } ?: return
        watch.latest = text
        if (watch.baseline == null) {
            // No read-back baseline (an input-connection-only field). The first event's
            // beforeText is the field as it stood before that change - a valid baseline
            // even when the event is our own insertion echoing: the diff then shows a pure
            // insertion, and learning ignores pure insertions. Only an event without a
            // beforeText falls back to settling on the newest text after a quiet spell.
            if (before != null && before.length <= MAX_FIELD_CHARS) {
                watch.baseline = before
                scheduleLearn()
            } else {
                scheduleSettle()
            }
            return
        }
        scheduleLearn()
    }

    private fun settle(watch: Pending) {
        if (pending !== watch) return
        val latest = watch.latest ?: return
        if (watch.baseline == null) watch.baseline = latest
    }

    private fun learn(watch: Pending) {
        if (pending !== watch) return
        val baseline = watch.baseline ?: return
        val latest = watch.latest ?: return
        if (latest == baseline) return
        val learned = PersonalDictionary.learn(baseline, latest)
            .filter { PersonalDictionary.containsHeard(watch.fragment, it.first) }
        // The baseline advances either way: the text as it stands now is the next diff's start.
        watch.baseline = latest
        if (learned.isEmpty()) return
        watch.fragment = PersonalDictionary.apply(watch.fragment, PersonalDictionary.withLearned(emptyList(), learned))
        DebugLog.i(TAG) { "dictionary learned ${learned.size} correction(s)" }
        onLearned(learned)
    }

    private fun scheduleSettle() {
        handler.removeCallbacks(settleTask)
        handler.postDelayed(settleTask, SETTLE_MS)
    }

    private fun scheduleLearn() {
        handler.removeCallbacks(learnTask)
        handler.postDelayed(learnTask, QUIET_MS)
    }

    // One task each: a newer event replaces the pending settle/learn, which is the debounce.
    private val settleTask = Runnable { pending?.let { settle(it) } }
    private val learnTask = Runnable { pending?.let { learn(it) } }

    private companion object {
        const val TAG = "Amber"
        const val WINDOW_MS = 3 * 60 * 1000L
        const val SETTLE_MS = 1_200L
        const val QUIET_MS = 1_000L
        const val MAX_FIELD_CHARS = 20_000
    }
}
