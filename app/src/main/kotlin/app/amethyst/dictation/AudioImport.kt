package app.amethyst.dictation

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import app.amethyst.Graph
import app.amethyst.R
import app.amethyst.Texts
import app.amethyst.core.audio.PcmAudio
import app.amethyst.core.engine.ChunkedTranscription
import app.amethyst.core.engine.CleanupRouting
import app.amethyst.core.engine.EngineKind
import app.amethyst.core.engine.OpenAiCompatibleEngine
import app.amethyst.core.engine.TranscribeOptions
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.amethyst.ui.Hint
import app.amethyst.ui.theme.AmberPalette
import app.amethyst.ui.theme.AmberShapes

/**
 * An externally recorded audio file becomes a dictation like any other: decoded to 16 kHz
 * mono PCM, written to the store first (so it is in History while it transcribes and stays
 * playable afterwards), then transcribed with the active engine, cleaned up the same way,
 * and left in History with its text for copying or re-inserting.
 *
 * A server engine gets the audio in pieces of at most 25 seconds, cut at the quietest point
 * nearby, through [ChunkedTranscription]: a long file cannot run into a provider's size or
 * timeout limits, and no piece waits for the 30-second window a whole-file upload would hit
 * at once. A local engine gets the whole file: Whisper slides its own windows over it and
 * Parakeet reads it whole.
 */
/** What an import is doing right now, for the progress dialog: one import at a time. */
object AudioImportState {

    enum class Stage { DECODING, TRANSCRIBING, CLEANING }

    sealed interface Phase {
        data class Working(val stage: Stage, val fraction: Float?, val fileName: String?) : Phase
        data class Done(val fileName: String?) : Phase
        data class Failed(val message: String) : Phase
    }

    val phase = MutableStateFlow<Phase?>(null)

    private var job: Job? = null

    /** Starts an import on the graph's scope; a running import is cancelled first. */
    fun start(graph: Graph, context: Context, uri: Uri) {
        job?.cancel()
        phase.value = Phase.Working(Stage.DECODING, null, AudioImporter.displayName(context, uri))
        job = graph.appScope.launch { AudioImporter.import(graph, context, uri) }
    }

    fun cancel() {
        job?.cancel()
        phase.value = null
    }

    fun dismiss() {
        phase.value = null
    }
}

object AudioImporter {

    /** The name the user picked the file by, for the progress dialog. */
    fun displayName(context: Context, uri: Uri): String? {
        val cursor = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        }.getOrNull() ?: return null
        return cursor.use { if (it.moveToFirst()) it.getString(0) else null }
    }

    /** Decodes, stores and transcribes the audio at [uri]; null where nothing usable came of it. */
    suspend fun import(graph: Graph, context: Context, uri: Uri): DictationEntry? = withContext(Dispatchers.IO) {
        val name = displayName(context, uri)
        var created: DictationEntry? = null
        try {
            val audio = decode(context, uri) { fraction ->
                AudioImportState.phase.value = AudioImportState.Phase.Working(AudioImportState.Stage.DECODING, fraction, name)
            } ?: run {
                AudioImportState.phase.value = AudioImportState.Phase.Failed(context.getString(R.string.import_decode_failed))
                return@withContext null
            }
            if (audio.samples.isEmpty()) {
                AudioImportState.phase.value = AudioImportState.Phase.Failed(context.getString(R.string.import_decode_failed))
                return@withContext null
            }
            val settings = graph.loadedSettings.filterNotNull().first()
            val config = settings.engines.firstOrNull { it.id == settings.activeEngineId } ?: settings.engines.firstOrNull()
            val entry = graph.dictationStore.add(audio, config?.id, config?.modelId, target = null)
            created = entry
            graph.dictationStore.markTranscribing(entry.id)
            transcribe(graph, context, entry, audio, settings, config, name)
            entry
        } catch (e: CancellationException) {
            created?.let { graph.dictationStore.markFailed(it.id, context.getString(R.string.import_cancelled)) }
            AudioImportState.phase.value = null
            throw e
        }
    }

    private suspend fun transcribe(
        graph: Graph,
        context: Context,
        entry: DictationEntry,
        audio: PcmAudio,
        settings: AmethystSettings,
        config: EngineConfig?,
        fileName: String?,
    ) {
        if (config == null) {
            val message = context.getString(R.string.queue_no_server)
            graph.dictationStore.markFailed(entry.id, message)
            AudioImportState.phase.value = AudioImportState.Phase.Failed(message)
            return
        }
        val engine = graph.engineFactory.create(config).getOrElse { error ->
            val message = Texts.failure(context, error)
            graph.dictationStore.markFailed(entry.id, message)
            AudioImportState.phase.value = AudioImportState.Phase.Failed(message)
            return
        }
        try {
            val options = TranscribeOptions(
                languageTag = LanguageList.forDictation(config),
                vocabularyHint = PersonalDictionary.hint(settings.personalDictionary),
            )
            AudioImportState.phase.value = AudioImportState.Phase.Working(AudioImportState.Stage.TRANSCRIBING, null, fileName)
            val result = if (engine is OpenAiCompatibleEngine) {
                val parts = splitAtQuiet(audio)
                val chunked = ChunkedTranscription(engine, options, CoroutineScope(Dispatchers.IO + SupervisorJob()))
                chunked.onChunkDone = { pendingMs ->
                    val total = audio.durationMs
                    AudioImportState.phase.value = AudioImportState.Phase.Working(
                        AudioImportState.Stage.TRANSCRIBING,
                        if (total > 0) (1f - pendingMs.toFloat() / total).coerceIn(0f, 1f) else null,
                        fileName,
                    )
                }
                parts.dropLast(1).forEach(chunked::submit)
                chunked.finish(parts.lastOrNull(), audio)
            } else {
                engine.transcribe(audio, options)
            }
            val failure = result.exceptionOrNull()
            if (failure != null) {
                val message = Texts.failure(context, failure)
                if (graph.dictationQueue.isRetryable(failure) && config.kind == EngineKind.OPENAI_COMPATIBLE) {
                    // The queue retries in the background; the dialog closes and History shows waiting.
                    graph.dictationStore.markPending(entry.id, message)
                    graph.dictationQueue.schedule()
                    AudioImportState.phase.value = null
                } else {
                    graph.dictationStore.markFailed(entry.id, message)
                    AudioImportState.phase.value = AudioImportState.Phase.Failed(message)
                    QueueNotifier.failed(context, message)
                }
                return
            }
            val transcript = result.getOrThrow()
            AudioImportState.phase.value = AudioImportState.Phase.Working(AudioImportState.Stage.CLEANING, null, fileName)
            val cleaned = clean(graph, transcript.text, settings)
            val text = PersonalDictionary.apply(cleaned, settings.personalDictionary)
            graph.dictationStore.markDone(entry.id, text, transcript.text, inserted = false, copied = false)
            AudioImportState.phase.value = AudioImportState.Phase.Done(fileName)
            QueueNotifier.ready(context, text, copied = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Never strand the entry in TRANSCRIBING (see DictationQueue for the queue's twin).
            val message = e.message ?: e.javaClass.simpleName
            graph.dictationStore.markFailed(entry.id, message)
            AudioImportState.phase.value = AudioImportState.Phase.Failed(message)
        } finally {
            engine.close()
        }
    }

    /** The same cleanup the queue runs, without the bubble and its progress ring. */
    private suspend fun clean(graph: Graph, raw: String, settings: AmethystSettings): String {
        Snippets.expand(raw, settings.snippets)?.let { return it }
        val decision = CleanupRouting.decide(settings, null, null) { graph.secretStore.has(it) }
        val choice = decision.choice ?: return raw
        val cleanup = graph.engineFactory.cleanupFor(choice, settings) ?: return raw
        val result = withTimeoutOrNull(ChatCleanup.timeoutMs(raw.length)) {
            cleanup.clean(
                raw,
                WritingStyle.AS_SPOKEN,
                instruction = null,
                generalInstruction = settings.cleanupInstruction,
                language = LanguageGuess.forDictation(raw, null, null),
                dictionary = settings.personalDictionary,
                level = settings.cleanupLevel,
            )
        }
        return result?.getOrNull()?.text ?: raw
    }

    /** Pieces of at most 25 s, cut at the quietest 200 ms window within 3 s of the mark. */
    private fun splitAtQuiet(audio: PcmAudio, maxMs: Int = 25_000): List<PcmAudio> {
        val rate = audio.sampleRate
        val maxSamples = rate * maxMs / 1000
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
        val mono = ShortArray(frames) { frame ->
            if (channels == 1) {
                interleaved[frame]
            } else {
                ((interleaved[frame * 2].toInt() + interleaved[frame * 2 + 1].toInt()) / 2).toShort()
            }
        }
        if (sampleRate == PcmAudio.DEFAULT_SAMPLE_RATE || frames == 0) return mono
        val outLength = (mono.size.toLong() * PcmAudio.DEFAULT_SAMPLE_RATE / sampleRate).toInt()
        val step = sampleRate.toDouble() / PcmAudio.DEFAULT_SAMPLE_RATE
        return ShortArray(outLength) { i ->
            val position = i * step
            val index = position.toInt()
            val next = min(index + 1, mono.lastIndex)
            val fraction = (position - index).toFloat()
            (mono[index] * (1 - fraction) + mono[next] * fraction).toInt().toShort()
        }
    }

/** What the import is doing, over whatever screen is up: stage, progress, and a way out. */
@Composable
fun ImportProgressDialog(onOpenHistory: () -> Unit) {
    val phase by AudioImportState.phase.collectAsStateWithLifecycle()
    val current = phase ?: return
    AlertDialog(
        onDismissRequest = { if (current !is AudioImportState.Phase.Working) AudioImportState.dismiss() },
        containerColor = AmberPalette.Surface,
        shape = AmberShapes.Card,
        title = { Text(stringResource(R.string.history_import), color = AmberPalette.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (current) {
                    is AudioImportState.Phase.Working -> {
                        Text(
                            stringResource(
                                when (current.stage) {
                                    AudioImportState.Stage.DECODING -> R.string.import_stage_decoding
                                    AudioImportState.Stage.TRANSCRIBING -> R.string.history_transcribing
                                    AudioImportState.Stage.CLEANING -> R.string.import_stage_cleaning
                                },
                            ),
                            color = AmberPalette.Text,
                            style = androidx.compose.material3.MaterialTheme.typography.bodyLarge,
                        )
                        if (!current.fileName.isNullOrBlank()) Hint(current.fileName)
                        val fraction = current.fraction
                        if (fraction != null) {
                            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                    is AudioImportState.Phase.Done -> {
                        Text(stringResource(R.string.import_done_text), color = AmberPalette.Text, style = androidx.compose.material3.MaterialTheme.typography.bodyLarge)
                        if (!current.fileName.isNullOrBlank()) Hint(current.fileName)
                    }
                    is AudioImportState.Phase.Failed -> Hint(current.message, AmberPalette.Error)
                }
            }
        },
        confirmButton = {
            when (current) {
                is AudioImportState.Phase.Done -> TextButton(onClick = {
                    AudioImportState.dismiss()
                    onOpenHistory()
                }) { Text(stringResource(R.string.import_view_history), color = AmberPalette.Primary) }
                is AudioImportState.Phase.Failed -> TextButton(onClick = { AudioImportState.dismiss() }) {
                    Text(stringResource(R.string.cancel), color = AmberPalette.Muted)
                }
                is AudioImportState.Phase.Working -> TextButton(onClick = { AudioImportState.cancel() }) {
                    Text(stringResource(R.string.cancel), color = AmberPalette.Error)
                }
            }
        },
        dismissButton = if (current is AudioImportState.Phase.Done) {
            { TextButton(onClick = { AudioImportState.dismiss() }) { Text(stringResource(R.string.import_close), color = AmberPalette.Muted) } }
        } else {
            null
        },
    )
}
}
