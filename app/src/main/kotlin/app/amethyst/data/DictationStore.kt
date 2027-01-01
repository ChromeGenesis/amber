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
        // Compact: the index is rewritten on every change.
        prettyPrint = false
    }
    private val mutex = Mutex()
    private val backfillLock = Mutex()
    private val loadComplete = kotlinx.coroutines.CompletableDeferred<Unit>()
    private val _entries = MutableStateFlow<List<DictationEntry>>(emptyList())
    private val _loaded = MutableStateFlow(false)
    private val _storageBytes = MutableStateFlow(0L)

    /** Newest first. */
    val entries: StateFlow<List<DictationEntry>> = _entries.asStateFlow()

    /** True once the index has been read; before that, an empty list is not "no history". */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    /** Bytes of all saved recordings, cached off the main thread for the history header. */
    val storageBytes: StateFlow<Long> = _storageBytes.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            try {
                mutex.withLock { loadLocked() }
            } finally {
                _loaded.value = true
                loadComplete.complete(Unit)
            }
        }
    }

    /** Waits until the index is read; the worker can start before the app's first frame. */
    suspend fun awaitLoaded() {
        loadComplete.await()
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

    /**
     * Fills in waveforms for entries saved before [DictationEntry.peaks] existed. Reads each
     * WAV in one streaming pass, off the main thread, and writes the index in small batches.
     * Entries whose peaks are already stored are skipped, so a later History open resumes
     * after however far an earlier one got.
     */
    suspend fun backfillPeaks() {
        awaitLoaded()
        if (!backfillLock.tryLock()) return
        try {
            withContext(Dispatchers.IO) {
                val missing = _entries.value.filter { it.peaks.isEmpty() && it.audioFile.isNotBlank() }
                if (missing.isEmpty()) return@withContext
                val batch = LinkedHashMap<String, List<Float>>(PEAK_BATCH)
                for (entry in missing) {
                    val peaks = runCatching { WaveformPeaks.peaksFromWav(audioFile(entry)) }.getOrDefault(emptyList())
                    if (peaks.isNotEmpty()) batch[entry.id] = peaks
                    if (batch.size >= PEAK_BATCH) {
                        savePeaksBatch(batch)
                        batch.clear()
                    }
                }
                if (batch.isNotEmpty()) savePeaksBatch(batch)
            }
        } finally {
            backfillLock.unlock()
        }
    }

    private suspend fun savePeaksBatch(peaks: Map<String, List<Float>>) {
        if (peaks.isEmpty()) return
        mutex.withLock {
            var changed = false
            val next = _entries.value.map { entry ->
                val found = peaks[entry.id]
                if (found != null && entry.peaks.isEmpty()) {
                    changed = true
                    entry.copy(peaks = found)
                } else {
                    entry
                }
            }
            if (changed) writeLocked(pruneLocked(next))
        }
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
        val next = pruneLocked(repaired).sortedByDescending { it.createdAt }
        _entries.value = next
        _storageBytes.value = storedBytes(next)
        if (next != saved) writeIndexLocked(next)
    }

    private fun writeLocked(list: List<DictationEntry>) {
        val sorted = list.sortedByDescending { it.createdAt }
        _entries.value = sorted
        _storageBytes.value = storedBytes(sorted)
        writeIndexLocked(sorted)
    }

    private fun writeIndexLocked(sorted: List<DictationEntry>) {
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

    private fun storedBytes(list: List<DictationEntry>): Long =
        list.sumOf { if (it.audioFile.isBlank()) 0L else File(dir, it.audioFile).length() }

    /**
     * Deletes only finished entries, oldest first, until the store is inside its limits. An
     * offline recording is never a casualty of someone else's history filling up.
     */
    private fun pruneLocked(list: List<DictationEntry>): List<DictationEntry> {
        val now = System.currentTimeMillis()
        val sizes = HashMap<String, Long>(list.size)
        var total = 0L
        for (entry in list) {
            val bytes = if (entry.audioFile.isBlank()) 0L else File(dir, entry.audioFile).length()
            sizes[entry.id] = bytes
            total += bytes
        }
        val removed = HashSet<String>()
        val finished = list.filter { it.finished }.sortedBy { it.completedAt ?: it.createdAt }
        for (candidate in finished) {
            val age = now - (candidate.completedAt ?: candidate.createdAt)
            val overCount = list.size - removed.size > MAX_ENTRIES
            val overBytes = total > MAX_BYTES
            val overAge = age > MAX_AGE_MS
            if (!overCount && !overBytes && !overAge) break
            if (candidate.audioFile.isNotBlank()) {
                val bytes = sizes[candidate.id] ?: 0L
                File(dir, candidate.audioFile).delete()
                total -= bytes
            }
            removed += candidate.id
        }
        return if (removed.isEmpty()) list else list.filterNot { it.id in removed }
    }

    companion object {
        /** Completed audio kept at most: about 130 minutes of 16 kHz mono WAV. */
        const val MAX_BYTES = 250L * 1024 * 1024
        const val MAX_ENTRIES = 200
        const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

        /** A worker that died mid-upload is allowed to be reclaimed after this. */
        const val STALE_TRANSCRIBING_MS = 15L * 60 * 1000

        /** Legacy waveform entries saved per index write during backfill. */
        private const val PEAK_BATCH = 8
    }
}
