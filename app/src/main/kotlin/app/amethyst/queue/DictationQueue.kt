package app.amethyst.queue

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.ListenableWorker.Result as WorkResult
import app.amethyst.AmethystApp
import app.amethyst.Graph
import app.amethyst.R
import app.amethyst.Texts
import app.amethyst.core.engine.CleanupRouting
import app.amethyst.core.engine.EngineKind
import app.amethyst.core.engine.OpenAiCompatibleEngine
import app.amethyst.core.engine.Problem
import app.amethyst.core.engine.ResilientTranscription
import app.amethyst.core.engine.Servers
import app.amethyst.core.engine.SttFailure
import app.amethyst.core.engine.TranscribeOptions
import app.amethyst.core.settings.AmethystSettings
import app.amethyst.core.settings.AppProfiles
import app.amethyst.core.settings.EngineConfig
import app.amethyst.core.settings.LanguageList
import app.amethyst.core.settings.WritingStyle
import app.amethyst.core.text.ChatCleanup
import app.amethyst.core.text.LanguageGuess
import app.amethyst.core.text.PersonalDictionary
import app.amethyst.data.DictationEntry
import app.amethyst.data.DictationStore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The durable side of dictation: every server recording is written before it is sent, and a
 * recording that cannot be sent now waits for WorkManager to try again when the network is back.
 *
 * The worker never touches the microphone or the bubble. It reads the WAV, asks the current
 * server engine, runs the same cleanup as the interactive path, stores the text, and then tries
 * to put it where the dictation started - or on the clipboard if that field is gone.
 */
class DictationQueue(
    private val graph: Graph,
    private val context: Context,
) {
    private val store: DictationStore get() = graph.dictationStore

    /** Ask WorkManager for a run; unique work means a hundred taps still make one queue. */
    fun schedule() {
        val request = OneTimeWorkRequestBuilder<DictationQueueWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        runCatching {
            // Append rather than drop: a recording saved while the worker is mid-upload must
            // still get its own pass after the current one.
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }

    /** One worker pass. Oldest entry first; a temporary failure leaves the rest for the retry. */
    suspend fun process(): WorkResult {
        store.awaitLoaded()
        val pending = store.pending()
        if (pending.isEmpty()) return WorkResult.success()
        if (!isOnline()) return WorkResult.retry()

        val settings = graph.loadedSettings.filterNotNull().first()
        val config = resolveEngine(settings)
        if (config == null) {
            pending.forEach { store.markFailed(it.id, context.getString(R.string.queue_no_server)) }
            return WorkResult.success()
        }

        var retry = false
        for (entry in pending) {
            if (!isOnline()) {
                retry = true
                break
            }
            store.markTranscribing(entry.id)
            val outcome = try {
                transcribe(entry, config, settings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // An engine or transport that throws instead of answering must not strand the
                // entry in TRANSCRIBING or stop the entries behind it: back to PENDING for the
                // WorkManager retry, like every other temporary failure.
                Outcome.Temporary(e.message ?: e.javaClass.simpleName)
            }
            when (outcome) {
                is Outcome.Done -> {
                    store.markDone(entry.id, outcome.text, outcome.raw, inserted = false, copied = false)
                    val delivery = try {
                        graph.dictation.deliverQueued(entry, outcome.text)
                    } catch (e: Exception) {
                        android.util.Log.w("Amber", "queued delivery failed", e)
                        app.amethyst.dictation.DeliveryResult(false, false)
                    }
                    store.markDelivered(entry.id, delivery.inserted, delivery.copied)
                    QueueNotifier.ready(context, outcome.text, delivery.copied)
                }
                is Outcome.Temporary -> {
                    store.markPending(entry.id, outcome.message)
                    retry = true
                    break
                }
                is Outcome.Permanent -> {
                    store.markFailed(entry.id, outcome.message)
                    QueueNotifier.failed(context, outcome.message)
                }
            }
        }
        return if (retry) WorkResult.retry() else WorkResult.success()
    }

    private suspend fun transcribe(
        entry: DictationEntry,
        config: EngineConfig,
        settings: AmethystSettings,
    ): Outcome = withContext(Dispatchers.IO) {
        val audio = store.loadAudio(entry)
            ?: return@withContext Outcome.Permanent(context.getString(R.string.queue_audio_missing))
        val engine = graph.engineFactory.create(config).getOrElse { error ->
            return@withContext Outcome.Permanent(Texts.failure(context, error))
        }
        try {
            val options = TranscribeOptions(
                languageTag = LanguageList.forDictation(config),
                vocabularyHint = PersonalDictionary.hint(settings.personalDictionary),
            )
            // A long recording can be larger than one server request takes: pieces, never the whole file.
            val result = if (engine is OpenAiCompatibleEngine) {
                ResilientTranscription(engine, options).transcribe(audio)
            } else {
                engine.transcribe(audio, options)
            }
            val failure = result.exceptionOrNull()
            if (failure != null) {
                val message = Texts.failure(context, failure)
                return@withContext if (isRetryable(failure)) Outcome.Temporary(message) else Outcome.Permanent(message)
            }
            val transcript = result.getOrThrow()
            val cleaned = clean(transcript.text, entry.targetPackage, settings)
            Outcome.Done(
                raw = transcript.text,
                text = PersonalDictionary.apply(cleaned, settings.personalDictionary),
            )
        } finally {
            engine.close()
        }
    }

    /** The same cleanup the interactive path uses, without the bubble and its progress ring. */
    private suspend fun clean(raw: String, targetPackage: String?, settings: AmethystSettings): String {
        // Snippets expand before any cleanup, exactly as on the interactive path.
        app.amethyst.core.text.Snippets.expand(raw, settings.snippets)?.let { return it }
        val decision = CleanupRouting.decide(settings, targetPackage, null) { graph.secretStore.has(it) }
        val choice = decision.choice ?: return raw
        val cleanup = graph.engineFactory.cleanupFor(choice, settings) ?: return raw
        val profile = AppProfiles.forPackage(settings.profiles, targetPackage)
        val style = profile?.style ?: WritingStyle.AS_SPOKEN
        val language = LanguageGuess.forDictation(raw, null, null)
        val result = withTimeoutOrNull(ChatCleanup.timeoutMs(raw.length)) {
            cleanup.clean(
                raw,
                style,
                instruction = profile?.instruction,
                generalInstruction = settings.cleanupInstruction,
                language = language,
                dictionary = settings.personalDictionary,
                level = settings.cleanupLevel,
            )
        }
        return result?.getOrNull()?.text ?: raw
    }

    private fun resolveEngine(settings: AmethystSettings): EngineConfig? {
        val servers = settings.engines.filter {
            it.kind == EngineKind.OPENAI_COMPATIBLE && Servers.recognizes(it)
        }
        return servers.firstOrNull { it.id == settings.activeEngineId } ?: servers.firstOrNull()
    }

    fun isRetryable(error: Throwable): Boolean {
        val failure = error as? SttFailure ?: return false
        if (failure.serviceUnavailable) return true
        return when (failure.problem) {
            Problem.RateLimited -> true
            is Problem.ServiceDown -> true
            is Problem.ServerError -> true
            is Problem.NoConnection -> true
            is Problem.NoAnswerInTime -> true
            else -> false
        }
    }

    fun isOnline(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private sealed interface Outcome {
        data class Done(val raw: String, val text: String) : Outcome
        data class Temporary(val message: String) : Outcome
        data class Permanent(val message: String) : Outcome
    }

    companion object {
        const val WORK_NAME = "dictation-queue"
    }
}

class DictationQueueWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): WorkResult =
        AmethystApp.graph(applicationContext).dictationQueue.process()
}
