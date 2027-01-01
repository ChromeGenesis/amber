package app.amethyst.dictation

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import app.amethyst.Graph
import app.amethyst.R
import app.amethyst.Texts
import app.amethyst.core.audio.PcmAudio
import app.amethyst.core.engine.CleanupRouting
import app.amethyst.core.engine.EngineKind
import app.amethyst.core.engine.OpenAiCompatibleEngine
import app.amethyst.core.engine.ResilientTranscription
import app.amethyst.core.engine.TranscribeOptions
import app.amethyst.core.engine.WaitProgress
import app.amethyst.core.settings.AmethystSettings
import app.amethyst.core.settings.EngineConfig
import app.amethyst.core.settings.LanguageList
import app.amethyst.core.settings.WritingStyle
import app.amethyst.core.text.ChatCleanup
import app.amethyst.core.text.LanguageGuess
import app.amethyst.core.text.PersonalDictionary
import app.amethyst.core.text.Snippets
import app.amethyst.data.DictationEntry
import app.amethyst.queue.QueueNotifier
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * An externally recorded audio file becomes a dictation like any other: decoded to 16 kHz
 * mono PCM, written to the store first (so it is in History while it transcribes and stays
 * playable afterwards), then transcribed with the active engine, cleaned up the same way,
 * and left in History with its text for copying or re-inserting.
 *
 * A server engine gets the audio in pieces cut at quiet points through
 * [ResilientTranscription]: a long file cannot run into a provider's size or timeout limits,
 * and a failed piece is retried or cut smaller instead of sending the whole recording, which
 * would be too large for one request. A local engine gets the whole file: Whisper slides its
 * own windows over it and Parakeet reads it whole.
 *
 * The progress is shown on the floating bubble ([AudioImportState]), so it stays visible when
 * the user leaves Amber; the History entry is there either way.
 */
object AudioImportState {

    enum class Stage { DECODING, TRANSCRIBING, CLEANING }

    sealed interface Phase {
        data class Working(val stage: Stage, val fileName: String?, val work: WaitProgress? = null) : Phase
        data class Done(val fileName: String?) : Phase
        data class Failed(val message: String) : Phase
        data class Queued(val message: String) : Phase
    }

    val phase = MutableStateFlow<Phase?>(null)

    private var job: Job? = null
    private var clearJob: Job? = null

    /** Each import gets an id, so a cancelled one can never clear the state of the next. */
    @Volatile
    private var run = 0

    /** Starts an import on the graph's scope; a running import is cancelled first. */
    fun start(graph: Graph, context: Context, uri: Uri) {
        val app = context.applicationContext
        val id = ++run
        job?.cancel()
        clearJob?.cancel()
        phase.value = Phase.Working(Stage.DECODING, AudioImporter.displayName(app, uri))
        job = graph.appScope.launch { AudioImporter.import(graph, app, uri, id) }
    }

    fun cancel() {
        run++
        clearJob?.cancel()
        job?.cancel()
        phase.value = null
    }

    fun dismiss() {
        run++
        clearJob?.cancel()
        phase.value = null
    }

    /** A stage began or changed its ring; the bubble picks the new WaitProgress up from here. */
    fun working(id: Int, stage: Stage, fileName: String?, work: WaitProgress?) {
        if (id != run) return
        clearJob?.cancel()
        phase.value = Phase.Working(stage, fileName, work)
    }

    /** Shows a finished, queued or failed import for a moment, then lets the bubble rest. */
    fun finish(graph: Graph, id: Int, terminal: Phase) {
        if (id != run) return
        clearJob?.cancel()
        phase.value = terminal
        clearJob = graph.appScope.launch {
            delay(TERMINAL_DISPLAY_MS)
            if (id == run && phase.value == terminal) phase.value = null
        }
    }

    fun clear(id: Int) {
        if (id != run) return
        clearJob?.cancel()
        phase.value = null
    }

    /** Long enough to see the tick or the shake and the toast, short enough not to linger. */
    private const val TERMINAL_DISPLAY_MS = 3_500L
}

object AudioImporter {

    /** The name the user picked the file by. */
    fun displayName(context: Context, uri: Uri): String? {
        val cursor = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        }.getOrNull() ?: return null
        return cursor.use { if (it.moveToFirst()) it.getString(0) else null }
    }

    /** Decodes, stores and transcribes the audio at [uri]; null where nothing usable came of it. */
    suspend fun import(graph: Graph, context: Context, uri: Uri, id: Int): DictationEntry? = withContext(Dispatchers.IO) {
        val name = displayName(context, uri)
        var created: DictationEntry? = null
        try {
            val wait = WaitProgress(SystemClock::elapsedRealtime)
            wait.plan(WaitProgress.Step.DECODE to DECODE_ESTIMATE_MS)
            wait.report(WaitProgress.Step.DECODE, 0f, upTo = DECODE_SHARE)
            AudioImportState.working(id, AudioImportState.Stage.DECODING, name, wait)
            val audio = decode(context, uri) { fraction ->
                if (fraction != null) wait.report(WaitProgress.Step.DECODE, fraction * DECODE_SHARE)
            } ?: run {
                AudioImportState.finish(graph, id, AudioImportState.Phase.Failed(context.getString(R.string.import_decode_failed)))
                return@withContext null
            }
            if (audio.samples.isEmpty()) {
                AudioImportState.finish(graph, id, AudioImportState.Phase.Failed(context.getString(R.string.import_decode_failed)))
                return@withContext null
            }
            wait.report(WaitProgress.Step.DECODE, DECODE_SHARE)
            val settings = graph.loadedSettings.filterNotNull().first()
            val config = settings.engines.firstOrNull { it.id == settings.activeEngineId } ?: settings.engines.firstOrNull()
            val entry = graph.dictationStore.add(audio, config?.id, config?.modelId, target = null)
            created = entry
            graph.dictationStore.markTranscribing(entry.id)
            transcribe(graph, context, id, entry, audio, settings, config, name, wait)
            entry
        } catch (e: CancellationException) {
            created?.let { graph.dictationStore.markFailed(it.id, context.getString(R.string.import_cancelled)) }
            AudioImportState.clear(id)
            throw e
        }
    }

    private suspend fun transcribe(
        graph: Graph,
        context: Context,
        id: Int,
        entry: DictationEntry,
        audio: PcmAudio,
        settings: AmethystSettings,
        config: EngineConfig?,
        fileName: String?,
        wait: WaitProgress,
    ) {
        if (config == null) {
            val message = context.getString(R.string.queue_no_server)
            graph.dictationStore.markFailed(entry.id, message)
            AudioImportState.finish(graph, id, AudioImportState.Phase.Failed(message))
            return
        }
        val engine = graph.engineFactory.create(config).getOrElse { error ->
            val message = Texts.failure(context, error)
            graph.dictationStore.markFailed(entry.id, message)
            AudioImportState.finish(graph, id, AudioImportState.Phase.Failed(message))
            return
        }
        try {
            val caps = engine.capabilities
            val server = engine is OpenAiCompatibleEngine
            val engineKey = "${config.id}/${config.modelId}"
            val recognizeMs = graph.recognitionEstimate.expectedMs(
                engineKey,
                audio.durationMs,
                caps.typicalRate,
                caps.overheadMs,
            )
            val uploadMs = if (server) {
                graph.recognitionEstimate.expectedMs("upload/$engineKey", audio.durationMs, UPLOAD_RATE, 0L)
            } else {
                0L
            }
            val cleanupMs = expectedCleanupMs(
                graph,
                settings,
                (audio.durationMs * CHARS_PER_AUDIO_MS).toLong(),
            )
            wait.plan(
                *listOfNotNull(
                    (WaitProgress.Step.UPLOAD to uploadMs).takeIf { server },
                    WaitProgress.Step.RECOGNIZE to recognizeMs,
                    cleanupMs?.let { WaitProgress.Step.CLEANUP to it },
                ).toTypedArray(),
            )
            AudioImportState.working(id, AudioImportState.Stage.TRANSCRIBING, fileName, wait)
            val options = TranscribeOptions(
                languageTag = LanguageList.forDictation(config),
                vocabularyHint = PersonalDictionary.hint(settings.personalDictionary),
                onUpload = if (server) {
                    { sent, total ->
                        if (total > 0) wait.report(WaitProgress.Step.UPLOAD, sent.toFloat() / total)
                        if (total in 1..sent) wait.begin(WaitProgress.Step.RECOGNIZE)
                    }
                } else {
                    null
                },
            )
            val result = if (server) {
                ResilientTranscription(engine, options).transcribe(audio) { doneMs, totalMs ->
                    if (totalMs > 0) {
                        wait.report(
                            WaitProgress.Step.RECOGNIZE,
                            (doneMs.toFloat() / totalMs).coerceIn(0f, 1f),
                            upTo = 1f,
                        )
                    }
                }
            } else {
                engine.transcribe(audio, options)
            }
            val failure = result.exceptionOrNull()
            if (failure != null) {
                val message = Texts.failure(context, failure)
                if (graph.dictationQueue.isRetryable(failure) && config.kind == EngineKind.OPENAI_COMPATIBLE) {
                    // The queue retries in the background, with the durable entry in History.
                    graph.dictationStore.markPending(entry.id, message)
                    graph.dictationQueue.schedule()
                    AudioImportState.finish(graph, id, AudioImportState.Phase.Queued(context.getString(R.string.queue_saved)))
                } else {
                    graph.dictationStore.markFailed(entry.id, message)
                    AudioImportState.finish(graph, id, AudioImportState.Phase.Failed(message))
                    QueueNotifier.failed(context, message)
                }
                return
            }
            val transcript = result.getOrThrow()
            AudioImportState.working(id, AudioImportState.Stage.CLEANING, fileName, wait)
            val cleaned = clean(graph, transcript.text, settings, wait)
            val text = PersonalDictionary.apply(cleaned, settings.personalDictionary)
            graph.dictationStore.markDone(entry.id, text, transcript.text, inserted = false, copied = false)
            AudioImportState.finish(graph, id, AudioImportState.Phase.Done(fileName))
            QueueNotifier.ready(context, text, copied = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Never strand the entry in TRANSCRIBING (see DictationQueue for the queue's twin).
            val message = e.message ?: e.javaClass.simpleName
            graph.dictationStore.markFailed(entry.id, message)
            AudioImportState.finish(graph, id, AudioImportState.Phase.Failed(message))
        } finally {
            engine.close()
        }
    }

    /** What the cleanup of [chars] characters is expected to take here, or null when none is chosen. */
    private fun expectedCleanupMs(graph: Graph, settings: AmethystSettings, chars: Long): Long? {
        val choice = CleanupRouting.decide(settings, null, null) { graph.secretStore.has(it) }.choice ?: return null
        val key = "cleanup/${choice.engineId}/${choice.model}"
        return graph.recognitionEstimate.expectedMs(key, chars, CLEANUP_RATE, CLEANUP_OVERHEAD_MS)
    }

    /** The same cleanup the queue runs, with its progress on the import's ring instead of the bubble's. */
    private suspend fun clean(
        graph: Graph,
        raw: String,
        settings: AmethystSettings,
        wait: WaitProgress,
    ): String {
        Snippets.expand(raw, settings.snippets)?.let { return it }
        val decision = CleanupRouting.decide(settings, null, null) { graph.secretStore.has(it) }
        val choice = decision.choice ?: return raw
        val cleanup = graph.engineFactory.cleanupFor(choice, settings) ?: return raw
        val chars = raw.length.toLong()
        val key = "cleanup/${choice.engineId}/${choice.model}"
        wait.plan(
            WaitProgress.Step.CLEANUP to graph.recognitionEstimate.expectedMs(key, chars, CLEANUP_RATE, CLEANUP_OVERHEAD_MS),
        )
        val result = withTimeoutOrNull(ChatCleanup.timeoutMs(raw.length)) {
            cleanup.clean(
                raw,
                WritingStyle.AS_SPOKEN,
                instruction = null,
                generalInstruction = settings.cleanupInstruction,
                language = LanguageGuess.forDictation(raw, null, null),
                dictionary = settings.personalDictionary,
                level = settings.cleanupLevel,
            ) { done -> wait.report(WaitProgress.Step.CLEANUP, done) }
        }
        return result?.getOrNull()?.text ?: raw
    }

    /** Any audio the platform can decode becomes 16 kHz mono PCM; null where it cannot. */
    private fun decode(context: Context, uri: Uri, onProgress: (Float?) -> Unit = {}): PcmAudio? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull { at ->
                extractor.getTrackFormat(at).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val durationUs = runCatching { format.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(-1L)
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
            var encoding = runCatching { format.getInteger(MediaFormat.KEY_PCM_ENCODING) }.getOrDefault(AudioFormat.ENCODING_PCM_16BIT)

            val codec = MediaCodec.createDecoderByType(mime)
            val chunks = mutableListOf<ShortArray>()
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                while (!outputDone) {
                    if (!inputDone) {
                        val inputAt = codec.dequeueInputBuffer(10_000)
                        if (inputAt >= 0) {
                            val buffer = codec.getInputBuffer(inputAt) ?: break
                            val size = extractor.readSampleData(buffer, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(inputAt, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val timeUs = extractor.sampleTime
                                codec.queueInputBuffer(inputAt, 0, size, timeUs, 0)
                                extractor.advance()
                                onProgress(if (durationUs > 0) (timeUs.toFloat() / durationUs).coerceIn(0f, 1f) else null)
                            }
                        }
                    }
                    val outputAt = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outputAt >= 0 -> {
                            val buffer = codec.getOutputBuffer(outputAt)
                            if (buffer != null && info.size > 0) {
                                chunks += pcmChunk(buffer, info.offset, info.size, encoding)
                            }
                            codec.releaseOutputBuffer(outputAt, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                        outputAt == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val changed = codec.outputFormat
                            sampleRate = changed.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = changed.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
                            encoding = runCatching { changed.getInteger(MediaFormat.KEY_PCM_ENCODING) }.getOrDefault(encoding)
                        }
                    }
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
            val total = chunks.sumOf { it.size }
            if (total == 0) return null
            val interleaved = ShortArray(total)
            var at = 0
            for (chunk in chunks) {
                chunk.copyInto(interleaved, at)
                at += chunk.size
            }
            chunks.clear()
            return PcmAudio(toMono16k(interleaved, sampleRate, channels), PcmAudio.DEFAULT_SAMPLE_RATE, 1)
        } catch (e: Exception) {
            return null
        } finally {
            extractor.release()
        }
    }

    private fun pcmChunk(buffer: ByteBuffer, offset: Int, size: Int, encoding: Int): ShortArray {
        val sliced = buffer.slice()
        sliced.position(offset)
        sliced.limit(offset + size)
        return if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            sliced.order(ByteOrder.LITTLE_ENDIAN)
            val floats = sliced.asFloatBuffer()
            ShortArray(floats.remaining()) { i -> (floats.get(i).coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort() }
        } else {
            sliced.order(ByteOrder.LITTLE_ENDIAN)
            val shorts = sliced.asShortBuffer()
            ShortArray(shorts.remaining()) { shorts.get(it) }
        }
    }

    private fun toMono16k(interleaved: ShortArray, sampleRate: Int, channels: Int): ShortArray {
        val frames = interleaved.size / channels
        if (frames == 0) return ShortArray(0)
        if (sampleRate == PcmAudio.DEFAULT_SAMPLE_RATE) {
            if (channels == 1) return interleaved
            return ShortArray(frames) { frame -> frameAt(interleaved, frame, channels) }
        }
        val outLength = (frames.toLong() * PcmAudio.DEFAULT_SAMPLE_RATE / sampleRate).toInt()
        val step = sampleRate.toDouble() / PcmAudio.DEFAULT_SAMPLE_RATE
        return ShortArray(outLength) { i ->
            val position = i * step
            val index = min(position.toInt(), frames - 1)
            val next = min(index + 1, frames - 1)
            val fraction = (position - index).toFloat()
            val a = frameAt(interleaved, index, channels)
            val b = frameAt(interleaved, next, channels)
            (a * (1 - fraction) + b * fraction).toInt().toShort()
        }
    }

    private fun frameAt(interleaved: ShortArray, frame: Int, channels: Int): Short =
        if (channels == 1) {
            interleaved[frame]
        } else {
            val at = frame * 2
            ((interleaved[at].toInt() + interleaved[at + 1].toInt()) / 2).toShort()
        }

    /** Decoding is mostly fixed cost; the clock creeps if the container gives no duration. */
    private const val DECODE_ESTIMATE_MS = 3_000L

    /** Decoding takes this share of the ring, leaving the rest for upload, recognition and cleanup. */
    private const val DECODE_SHARE = 0.08f

    /** About how many characters a millisecond of speech becomes - 15 a second - for planning the cleanup. */
    private const val CHARS_PER_AUDIO_MS = 0.015

    /** Upload milliseconds per millisecond of audio before this phone taught better: WAV at about 5 Mbit/s. */
    private const val UPLOAD_RATE = 0.05

    /** A cleanup's milliseconds per character, and its fixed cost, before this phone taught better. */
    private const val CLEANUP_RATE = 8.0
    private const val CLEANUP_OVERHEAD_MS = 500L
}
