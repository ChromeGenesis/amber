package app.amethyst.core.engine

import app.amethyst.core.audio.PcmAudio
import app.amethyst.core.privacy.TrustLevel
import app.amethyst.core.text.Transcript
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.delay

/**
 * Transcribes a long recording through a server engine in pieces of up to ten minutes, cut
 * at quiet points, one request at a time.
 *
 * A piece is large enough that an hour-long file is a handful of requests, not one per
 * half-minute; cuts only land in a pause so no word is split, and no audio is removed. The
 * piece length also follows the recording's format: no piece exceeds about 24 MB as WAV, so
 * a higher sample rate is cut shorter and still fits a 25 MB request.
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
 * far as its prompt, so sentences and spellings carry across the cuts. Pieces are ranges
 * into the recording and are copied one at a time, so a long file is not held twice.
 */
class ResilientTranscription(
    private val engine: SttEngine,
    private val options: TranscribeOptions,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val maxChunkMs: Int = DEFAULT_CHUNK_MS,
) {

    /** A slice of the recording, in frames of all channels; copied only when it is sent. */
    private data class Piece(val fromFrame: Int, val toFrame: Int, val startMs: Long)

    suspend fun transcribe(
        audio: PcmAudio,
        onProgress: (doneMs: Long, totalMs: Long) -> Unit = { _, _ -> },
    ): Result<Transcript> {
        val startedAt = clock()
        val totalMs = audio.durationMs.coerceAtLeast(1L)

        val queue = ArrayDeque<Piece>()
        var offset = 0L
        val cuts = cutFrames(audio, 0, audio.frameCount, effectiveMaxChunkMs(audio))
        for (i in 0 until cuts.size - 1) {
            val part = Piece(cuts[i], cuts[i + 1], offset)
            queue.addLast(part)
            offset += partMs(audio, part)
        }

        val texts = mutableListOf<String>()
        var lockedLanguage: String? = null
        var weakestTrust: TrustLevel? = null
        var servedBy: String? = null
        var doneMs = 0L

        while (queue.isNotEmpty()) {
            val piece = queue.removeFirst()
            val pieceMs = partMs(audio, piece)
            val slice = if (piece.fromFrame == 0 && piece.toFrame == audio.frameCount) {
                audio
            } else {
                slice(audio, piece.fromFrame, piece.toFrame)
            }
            var retries = 0
            var split = false
            while (true) {
                val chunkOptions = options.copy(
                    languageTag = lockedLanguage ?: options.languageTag,
                    precedingText = ChunkedTranscription.join(texts).takeLast(PROMPT_CHARS).ifBlank { null },
                )
                val result = engine.transcribe(slice, chunkOptions)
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
                        val halfMs = (pieceMs / 2).toInt()
                        if (halfMs >= MIN_SPLIT_MS) {
                            val cuts = cutFrames(audio, piece.fromFrame, piece.toFrame, halfMs)
                            if (cuts.size > 2) {
                                var subStart = piece.startMs
                                val pieces = (0 until cuts.size - 1).map { i ->
                                    Piece(cuts[i], cuts[i + 1], subStart).also { subStart += partMs(audio, it) }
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
                doneMs += pieceMs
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

    private fun partMs(audio: PcmAudio, piece: Piece): Long =
        (piece.toFrame - piece.fromFrame).toLong() * 1000L / audio.sampleRate

    private fun slice(audio: PcmAudio, fromFrame: Int, toFrame: Int): PcmAudio {
        val channels = audio.channels
        return PcmAudio(
            audio.samples.copyOfRange(fromFrame * channels, toFrame * channels),
            audio.sampleRate,
            channels,
        )
    }

    /**
     * Cuts frames [from]..[to] into pieces of at most [maxMs], each cut at the quietest
     * 200 ms window within 3 s of the mark. Returns frame boundaries, [from] first and [to]
     * last.
     */
    private fun cutFrames(audio: PcmAudio, from: Int, to: Int, maxMs: Int): IntArray {
        val frames = to - from
        val perPiece = min(
            max(1L, audio.sampleRate.toLong() * maxMs.toLong() / 1000L),
            Int.MAX_VALUE.toLong(),
        ).toInt()
        if (frames <= perPiece) return intArrayOf(from, to)

        val rate = audio.sampleRate.toLong()
        val channels = audio.channels.toLong()
        val windowFrames = max(1L, rate / 5)
        val windowSamples = (windowFrames * channels).toInt()
        val fiveSeconds = rate * 5
        val threeSeconds = rate * 3
        val stepFrames = max(1L, rate / 10)
        val out = mutableListOf(from)
        var start = from.toLong()
        val endFrame = to.toLong()
        while (start < endFrame) {
            var end = min(endFrame, start + perPiece)
            if (end < endFrame) {
                val lo = max(start + fiveSeconds, end - threeSeconds)
                val hi = min(endFrame - windowFrames, end + threeSeconds)
                var best = end
                var bestRms = Double.MAX_VALUE
                var p = lo
                while (p <= hi) {
                    val level = PcmAudio.rms(audio.samples, (p * channels).toInt(), windowSamples)
                    if (level < bestRms) {
                        bestRms = level
                        best = p
                    }
                    p += stepFrames
                }
                end = best
            }
            if (end <= start) end = min(endFrame, start + perPiece)
            out += end.toInt()
            start = end
        }
        return out.toIntArray()
    }

    /** A WAV piece stays below the 25 MB services accept, with room for a quiet-point cut. */
    private fun effectiveMaxChunkMs(audio: PcmAudio): Int {
        val bytesPerSecond = audio.sampleRate.toLong() * audio.channels * 2L
        val budgetMs = ((MAX_WAV_BYTES - PcmAudio.WAV_HEADER_SIZE) * 1000L / bytesPerSecond)
            .coerceAtLeast(MIN_SPLIT_MS.toLong())
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
        return min(maxChunkMs, budgetMs)
    }

    companion object {
        /** Ten minutes: a 20-minute 16 kHz WAV is two requests of about 19 MB each. */
        const val DEFAULT_CHUNK_MS = 10 * 60 * 1000

        /** The shortest piece worth cutting further when a service calls it too long. */
        const val MIN_SPLIT_MS = 2_000

        const val PROMPT_CHARS = ChunkedTranscription.PROMPT_CHARS

        /** Under the 25 MB most services accept, leaving room for the cut's 3 s search. */
        private const val MAX_WAV_BYTES = 24_000_000

        private const val MAX_RATE_LIMIT_RETRIES = 8
        private const val MAX_SERVER_RETRIES = 3
        private const val MAX_NETWORK_RETRIES = 1
        private const val RATE_LIMIT_BASE_MS = 5_000L
        private const val MAX_BACKOFF_MS = 30_000L
        private const val MAX_RETRY_AFTER_MS = 120_000L

        private val LANGUAGE_CODE = Regex("^[a-z]{2,3}$")
    }
}
