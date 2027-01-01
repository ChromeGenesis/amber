package app.amethyst.core.engine

import app.amethyst.core.audio.PcmAudio
import app.amethyst.core.privacy.TrustLevel
import app.amethyst.core.text.Transcript
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.delay

/**
 * Transcribes a long recording through a server engine in pieces cut at quiet points, one
 * request at a time.
 *
 * Unlike [ChunkedTranscription], a failed piece never sends the whole recording in one go:
 * a long file does not fit a single request, which is what makes a service answer "too long"
 * in the first place. Instead:
 *
 * - a piece the service calls too long (413) is cut in half and both halves are tried;
 * - a rate limit (429) or a temporary service failure is retried, waiting as long as the
 *   service asks in Retry-After, otherwise with growing backoff;
 * - a piece with no speech is skipped, as in [ChunkedTranscription].
 *
 * The language the first piece was recognized in is kept, and each piece gets the text so
 * far as its prompt, so sentences and spellings carry across the cuts.
 */
class ResilientTranscription(
    private val engine: SttEngine,
    private val options: TranscribeOptions,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val maxChunkMs: Int = DEFAULT_CHUNK_MS,
) {

    private class Piece(val audio: PcmAudio, val startMs: Long)

    suspend fun transcribe(
        audio: PcmAudio,
        onProgress: (doneMs: Long, totalMs: Long) -> Unit = { _, _ -> },
    ): Result<Transcript> {
        val startedAt = clock()
        val totalMs = audio.durationMs.coerceAtLeast(1L)

        val queue = ArrayDeque<Piece>()
        var offset = 0L
        for (part in splitAtQuiet(audio, maxChunkMs)) {
            queue.addLast(Piece(part, offset))
            offset += part.durationMs
        }

        val texts = mutableListOf<String>()
        var lockedLanguage: String? = null
        var weakestTrust: TrustLevel? = null
        var servedBy: String? = null
        var doneMs = 0L

        while (queue.isNotEmpty()) {
            val piece = queue.removeFirst()
            var retries = 0
            var split = false
            while (true) {
                val chunkOptions = options.copy(
                    languageTag = lockedLanguage ?: options.languageTag,
                    precedingText = ChunkedTranscription.join(texts).takeLast(PROMPT_CHARS).ifBlank { null },
                )
                val result = engine.transcribe(piece.audio, chunkOptions)
                val error = result.exceptionOrNull()
                if (error == null) {
                    val transcript = result.getOrThrow()
                    texts += transcript.text
                    val language = transcript.detectedLanguage?.lowercase()
                    if (lockedLanguage == null && language != null && LANGUAGE_CODE.matches(language)) {
                        lockedLanguage = language
                    }
                    servedBy = transcript.servedBy ?: servedBy
                    weakestTrust = listOfNotNull(weakestTrust, transcript.trustLevel)
                        .maxByOrNull { it.strictness }
                } else if ((error as? SttFailure)?.nothingRecognized == true) {
                    // A pause, a cough or a piece the engine judged silence: nothing to keep.
                } else {
                    if (error.isTooLong()) {
                        val halfMs = (piece.audio.durationMs / 2).toInt()
                        if (halfMs >= MIN_SPLIT_MS) {
                            val parts = splitAtQuiet(piece.audio, halfMs)
                            if (parts.size > 1) {
                                var subStart = piece.startMs
                                val pieces = parts.map { part ->
                                    Piece(part, subStart).also { subStart += part.durationMs }
                                }
                                for (i in pieces.indices.reversed()) queue.addFirst(pieces[i])
                                split = true
                                break
                            }
                        }
                    }
                    val allowed = retriesFor(error)
                    if (retries < allowed) {
                        retries++
                        sleep(retryDelayMs(error, retries))
                        continue
                    }
                    return Result.failure(error)
                }
                doneMs += piece.audio.durationMs
                onProgress(min(doneMs, totalMs), totalMs)
                break
            }
            if (split) continue
        }

        val text = ChunkedTranscription.join(texts)
        if (text.isBlank()) {
            return Result.failure(SttFailure(SttFailure.NOTHING_RECOGNIZED, "no chunk contained speech"))
        }
        return Result.success(
            Transcript(
                text = text,
                engineId = engine.id,
                trustLevel = weakestTrust ?: engine.capabilities.trustLevel,
                latencyMs = clock() - startedAt,
                detectedLanguage = lockedLanguage,
                servedBy = servedBy,
            ),
        )
    }

    private fun Throwable.isTooLong(): Boolean = (this as? SttFailure)?.problem == Problem.RecordingTooLong

    /**
     * How often [error] is worth retrying: a rate limit gets more patience than an unreachable
     * server, which should hand over to the queue or the user quickly instead of hanging.
     */
    private fun retriesFor(error: Throwable): Int {
        val failure = error as? SttFailure ?: return 0
        return when (failure.problem) {
            Problem.RateLimited -> MAX_RATE_LIMIT_RETRIES
            is Problem.ServiceDown, is Problem.ServerError -> MAX_SERVER_RETRIES
            is Problem.NoConnection, is Problem.NoAnswerInTime -> MAX_NETWORK_RETRIES
            else -> if (failure.serviceUnavailable) MAX_NETWORK_RETRIES else 0
        }
    }

    private fun retryDelayMs(error: Throwable, attempt: Int): Long {
        val failure = error as? SttFailure
        failure?.retryAfterMs?.let { return it.coerceIn(0L, MAX_RETRY_AFTER_MS) }
        val base = when (failure?.problem) {
            Problem.RateLimited -> RATE_LIMIT_BASE_MS
            else -> 1_000L
        }
        val shift = (attempt - 1).coerceIn(0, 4)
        return (base shl shift).coerceAtMost(MAX_BACKOFF_MS)
    }

    /** Pieces of at most [maxMs], cut at the quietest 200 ms window within 3 s of the mark. */
    private fun splitAtQuiet(audio: PcmAudio, maxMs: Int): List<PcmAudio> {
        val rate = audio.sampleRate
        val maxSamples = max(1, rate * maxMs / 1000)
        if (audio.samples.size <= maxSamples) return listOf(audio)
        val window = max(1, rate / 5)
        val out = mutableListOf<PcmAudio>()
        var start = 0
        while (start < audio.samples.size) {
            var end = min(start + maxSamples, audio.samples.size)
            if (end < audio.samples.size) {
                val lo = max(start + rate * 5, end - rate * 3)
                val hi = min(audio.samples.size - window, end + rate * 3)
                var best = end
                var bestRms = Double.MAX_VALUE
                var p = lo
                while (p <= hi) {
                    val level = PcmAudio.rms(audio.samples, p, window)
                    if (level < bestRms) {
                        bestRms = level
                        best = p
                    }
                    p += max(1, rate / 10)
                }
                end = best
            }
            if (end > start) out += PcmAudio(audio.samples.copyOfRange(start, end), rate, audio.channels)
            start = end
        }
        return out.ifEmpty { listOf(audio) }
    }

    companion object {
        const val DEFAULT_CHUNK_MS = 25_000

        /** The shortest piece worth cutting further when a service calls it too long. */
        const val MIN_SPLIT_MS = 2_000

        const val PROMPT_CHARS = ChunkedTranscription.PROMPT_CHARS

        private const val MAX_RATE_LIMIT_RETRIES = 8
        private const val MAX_SERVER_RETRIES = 3
        private const val MAX_NETWORK_RETRIES = 1
        private const val RATE_LIMIT_BASE_MS = 5_000L
        private const val MAX_BACKOFF_MS = 30_000L
        private const val MAX_RETRY_AFTER_MS = 120_000L

        private val LANGUAGE_CODE = Regex("^[a-z]{2,3}$")
    }
}
