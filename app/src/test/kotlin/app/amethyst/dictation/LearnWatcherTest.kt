package app.amethyst.dictation

import android.os.Looper
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LearnWatcherTest {

    private val learned = mutableListOf<Pair<String, String>>()

    private fun watcher() = LearnWatcher(onLearned = { learned += it })

    private fun idlePastQuiet() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
    }

    @Test
    fun `a correction typed right after the insertion is learned against the read-back baseline`() {
        val watch = watcher()
        watch.onInserted("com.example.chat", "check AMBA now", baseline = "check AMBA now")
        watch.onTextChanged("com.example.chat", before = "check AMBA now", after = "check Amber now")
        idlePastQuiet()
        assertEquals(listOf("AMBA" to "Amber"), learned)
    }

    @Test
    fun `our own insertion echo teaches nothing`() {
        val watch = watcher()
        watch.onInserted("com.example.chat", "check AMBA now")
        // The insertion itself arriving as a text-changed event: before is the empty field,
        // after is the dictated text - a pure insertion, never a correction.
        watch.onTextChanged("com.example.chat", before = "", after = "check AMBA now")
        idlePastQuiet()
        assertEquals(emptyList<Pair<String, String>>(), learned)
    }

    @Test
    fun `a correction after the echo still learns from the first beforeText`() {
        val watch = watcher()
        watch.onInserted("com.example.chat", "check AMBA now")
        watch.onTextChanged("com.example.chat", before = "", after = "check AMBA now")
        idlePastQuiet()
        watch.onTextChanged("com.example.chat", before = "check AMBA now", after = "check Amber now")
        idlePastQuiet()
        assertEquals(listOf("AMBA" to "Amber"), learned)
    }

    @Test
    fun `edits in another app teach nothing`() {
        val watch = watcher()
        watch.onInserted("com.example.chat", "check AMBA now", baseline = "check AMBA now")
        watch.onTextChanged("com.other.app", before = "check AMBA now", after = "check Amber now")
        idlePastQuiet()
        assertEquals(emptyList<Pair<String, String>>(), learned)
    }
}
