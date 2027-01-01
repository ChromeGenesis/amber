package app.amethyst.data

import android.content.Context
import app.amethyst.core.audio.PcmAudio
import app.amethyst.core.audio.WaveformPeaks
import app.amethyst.core.insert.InputTarget
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class EntryStatus {
    /** Saved on disk, waiting for a server or for the network. */
    PENDING,

    /** An upload is in flight; older than [DictationStore.STALE_TRANSCRIBING_MS] counts as crashed. */
    TRANSCRIBING,

    /** Text is ready; [DictationEntry.text] is the cleaned result. */
    DONE,

    /** The server refused it, or it ran out of retries. The audio stays for a manual retry. */
    FAILED,
}

/**
 * One dictation that outlives the process: its WAV, its target app and its result. The index is
 * a small JSON file next to the audio; a recording is never sent until it is written here first.
 */
@Serializable
data class DictationEntry(
    val id: String,
    val createdAt: Long,
    val durationMs: Long,
    /** File name under the store's directory; WAV so both the engine and MediaPlayer can read it. */
    val audioFile: String,
    val status: EntryStatus = EntryStatus.PENDING,
    val text: String = "",
    val rawText: String = "",
    val engineId: String? = null,
    val modelId: String? = null,
    val targetPackage: String? = null,
    val targetWindowId: Int? = null,
    val targetFieldId: Int? = null,
    val error: String? = null,
    val attempts: Int = 0,
    val startedAt: Long? = null,
    val completedAt: Long? = null,
    val inserted: Boolean = false,
    val copied: Boolean = false,
    /** The recording's shape for its waveform; empty for entries saved before it existed. */
    val peaks: List<Float> = emptyList(),
) {
    val failed: Boolean get() = status == EntryStatus.FAILED
    val finished: Boolean get() = status == EntryStatus.DONE || status == EntryStatus.FAILED
    val waiting: Boolean get() = status == EntryStatus.PENDING || status == EntryStatus.TRANSCRIBING
}

/**
 * Durable history and offline queue in one place.
 *
 * Audio lives in filesDir/dictations, one WAV per entry, and the index beside it. Pending and
 * in-flight entries are never pruned: an offline recording must not disappear because the
 * history filled up. Completed and failed entries are pruned oldest first past the size,
 * count or age limit; the constants are deliberately generous and easy to tune.
 */
class DictationStore(
    context: Context,
    scope: CoroutineScope,
) {
    private val dir = File(context.filesDir, "dictations").apply { mkdirs() }
    private val indexFile = File(dir, "index.json")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val mutex = Mutex()
    private val loaded = kotlinx.coroutines.CompletableDeferred<Unit>()
    private val _entries = MutableStateFlow<List<DictationEntry>>(emptyList())

    /** Newest first. */
    val entries: StateFlow<List<DictationEntry>> = _entries.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            try {
                mutex.withLock { loadLocked() }
            } finally {
                loaded.complete(Unit)
            }
        }
    }

    /** Waits until the index is read; the worker can start before the app's first frame. */
    suspend fun awaitLoaded() {
        loaded.await()
    }

    /** Writes [audio] first, then returns the entry the queue and history share. */
    suspend fun add(
        audio: PcmAudio,
        engineId: String?,
        modelId: String?,
        target: InputTarget?,
    ): DictationEntry {
        awaitLoaded()
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                val id = UUID.randomUUID().toString()
                val name = "$id.wav"
                FileOutputStream(File(dir, name)).use(audio::writeWav)
                val entry = DictationEntry(
                    id = id,
                    createdAt = System.currentTimeMillis(),
                    durationMs = audio.durationMs,
                    audioFile = name,
                    engineId = engineId,
                    modelId = modelId,
                    targetPackage = target?.packageName,
                    targetWindowId = target?.windowId,
                    targetFieldId = target?.fieldId,
                    peaks = WaveformPeaks.peaks(audio),
                )
                val next = listOf(entry) + _entries.value
                writeLocked(pruneLocked(next))
                next.first { it.id == entry.id }
            }
        }
    }

    suspend fun markTranscribing(id: String) = update(id) {
        it.copy(
            status = EntryStatus.TRANSCRIBING,
            attempts = it.attempts + 1,
            startedAt = System.currentTimeMillis(),
            error = null,
        )
    }

    suspend fun markPending(id: String, error: String? = null) = update(id) {
        it.copy(status = EntryStatus.PENDING, startedAt = null, error = error)
    }

    suspend fun markDone(
        id: String,
        text: String,
        rawText: String,
        inserted: Boolean,
        copied: Boolean,
        error: String? = null,
    ) = update(id) {
        it.copy(
            status = EntryStatus.DONE,
            text = text,
            rawText = rawText,
            inserted = inserted,
            copied = copied,
            error = error,
            completedAt = System.currentTimeMillis(),
            startedAt = null,
        )
    }

    suspend fun markFailed(id: String, error: String) = update(id) {
        it.copy(
            status = EntryStatus.FAILED,
            error = error.take(500),
            completedAt = System.currentTimeMillis(),
            startedAt = null,
        )
    }

    /** The text is already safe; this only records where it went. */
    suspend fun markDelivered(id: String, inserted: Boolean, copied: Boolean) = update(id) {
        it.copy(inserted = inserted, copied = copied)
    }

    /** Keeps a waveform computed for an entry from before [DictationEntry.peaks] existed. */
    suspend fun savePeaks(id: String, peaks: List<Float>) = update(id) {
        it.copy(peaks = peaks)
    }

    /** Puts a failed or done entry back in line for another attempt. */
    suspend fun retry(id: String) = update(id) {
        it.copy(status = EntryStatus.PENDING, error = null, startedAt = null, attempts = 0)
    }

    /** Deletes these entries and their audio, waiting ones included - the user asked for exactly these. */
    suspend fun delete(ids: Collection<String>) {
        awaitLoaded()
        if (ids.isEmpty()) return
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val remove = _entries.value.filter { it.id in ids }
                remove.forEach { if (it.audioFile.isNotBlank()) File(dir, it.audioFile).delete() }
                writeLocked(_entries.value.filterNot { it.id in ids })
            }
        }
    }

    /** One entry, as the single-row Delete button asks for it. */
    suspend fun delete(id: String) = delete(listOf(id))

    /** Deletes only a finished entry's recording; its text and the entry itself stay. */
    suspend fun deleteAudio(id: String) {
        awaitLoaded()
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val entry = _entries.value.firstOrNull { it.id == id } ?: return@withLock
                if (entry.audioFile.isNotBlank()) File(dir, entry.audioFile).delete()
                writeLocked(_entries.value.map { if (it.id == id) it.copy(audioFile = "") else it })
            }
        }
    }

    /** Removes finished entries and their audio; pending and in-flight ones stay. */
    suspend fun clearCompleted() {
        awaitLoaded()
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val keep = _entries.value.filter { it.waiting }
                val remove = _entries.value.filterNot { it.waiting }
                remove.forEach { if (it.audioFile.isNotBlank()) File(dir, it.audioFile).delete() }
                writeLocked(keep)
            }
        }
    }

    /** Reclaims a process that died mid-upload, plus anything already waiting. Oldest first. */
    suspend fun pending(): List<DictationEntry> {
        awaitLoaded()
        val now = System.currentTimeMillis()
        return _entries.value
            .filter { entry ->
                entry.status == EntryStatus.PENDING ||
                    (entry.status == EntryStatus.TRANSCRIBING &&
                        now - (entry.startedAt ?: 0) > STALE_TRANSCRIBING_MS)
            }
            .sortedBy { it.createdAt }
    }

    fun audioFile(entry: DictationEntry): File = File(dir, entry.audioFile)

    suspend fun loadAudio(entry: DictationEntry): PcmAudio? = withContext(Dispatchers.IO) {
        if (entry.audioFile.isBlank()) return@withContext null
        runCatching { PcmAudio.fromWav(audioFile(entry).readBytes()) }.getOrNull()
    }

    suspend fun prune() {
        awaitLoaded()
        withContext(Dispatchers.IO) {
            mutex.withLock { writeLocked(pruneLocked(_entries.value)) }
        }
    }

    /** Bytes of all saved recordings, for the history header. */
    fun storageBytes(): Long = _entries.value.sumOf { if (it.audioFile.isBlank()) 0L else audioFile(it).length() }

    private suspend fun update(id: String, transform: (DictationEntry) -> DictationEntry) {
        awaitLoaded()
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val current = _entries.value
                val index = current.indexOfFirst { it.id == id }
                if (index < 0) return@withLock
                val next = current.toMutableList().apply { this[index] = transform(this[index]) }
                writeLocked(pruneLocked(next))
            }
        }
    }

    private fun loadLocked() {
        val saved = runCatching {
            if (!indexFile.exists()) emptyList() else json.decodeFromString<List<DictationEntry>>(indexFile.readText())
        }.getOrDefault(emptyList())
        // A recording whose file vanished cannot be retried; keep the text if it had any.
        val repaired = saved.map { entry ->
            when {
                entry.waiting && (entry.audioFile.isBlank() || !File(dir, entry.audioFile).exists()) ->
                    entry.copy(status = EntryStatus.FAILED, error = "The recording file is missing.")
                entry.status == EntryStatus.TRANSCRIBING ->
                    // Loading runs once at process start, so no upload owns this entry here: a
                    // worker that marked it transcribing died with the last process. It goes
                    // back to waiting instead of showing "transcribing" forever.
                    entry.copy(status = EntryStatus.PENDING, startedAt = null)
                else -> entry
            }
        }
        // A crash between writing a WAV and updating the index leaves an orphan. It has no
        // entry to play or retry, so it is removed instead of occupying the storage budget.
        val known = repaired.mapTo(HashSet()) { it.audioFile }
        dir.listFiles { file -> file.isFile && file.extension == "wav" && file.name !in known }
            ?.forEach { it.delete() }
        // Enforce the limits on opening too: age and count catch up even if no new dictation
        // has come in since the last start (the per-update prune only runs when one does).
        _entries.value = pruneLocked(repaired).sortedByDescending { it.createdAt }
        writeLocked(_entries.value)
    }

    private fun writeLocked(list: List<DictationEntry>) {
        val sorted = list.sortedByDescending { it.createdAt }
        _entries.value = sorted
        val temp = File(dir, "index.json.tmp")
        runCatching {
            temp.writeText(json.encodeToString(sorted))
            if (!temp.renameTo(indexFile)) {
                indexFile.writeText(temp.readText())
                temp.delete()
            }
        }.onFailure {
            temp.delete()
        }
    }

    /**
     * Deletes only finished entries, oldest first, until the store is inside its limits. An
     * offline recording is never a casualty of someone else's history filling up.
     */
    private fun pruneLocked(list: List<DictationEntry>): List<DictationEntry> {
        val now = System.currentTimeMillis()
        val keep = list.toMutableList()
        var total = keep.sumOf { if (it.audioFile.isBlank()) 0L else File(dir, it.audioFile).length() }

        fun oldestFinished(): DictationEntry? = keep
            .filter { it.finished }
            .minByOrNull { it.completedAt ?: it.createdAt }

        while (true) {
            val candidate = oldestFinished() ?: break
            val age = now - (candidate.completedAt ?: candidate.createdAt)
            val overCount = keep.size > MAX_ENTRIES
            val overBytes = total > MAX_BYTES
            val overAge = age > MAX_AGE_MS
            if (!overCount && !overBytes && !overAge) break
            if (candidate.audioFile.isNotBlank()) {
                val bytes = File(dir, candidate.audioFile).length()
                File(dir, candidate.audioFile).delete()
                total -= bytes
            }
            keep.remove(candidate)
        }
        return keep
    }

    companion object {
        /** Completed audio kept at most: about 130 minutes of 16 kHz mono WAV. */
        const val MAX_BYTES = 250L * 1024 * 1024
        const val MAX_ENTRIES = 200
        const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

        /** A worker that died mid-upload is allowed to be reclaimed after this. */
        const val STALE_TRANSCRIBING_MS = 15L * 60 * 1000
    }
}
