package app.amethyst.engine

import android.content.Context
import app.amethyst.core.engine.whisper.WhisperRuntime
import app.amethyst.core.engine.whisper.WhisperRuntimeException
import app.amethyst.core.engine.whisper.WhisperTimings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Personal fork (ChromeGenesis): local Whisper is not part of this build. The native
 * whisper.cpp/JNI layer was removed to keep the APK and the build lean; recognition is
 * Android's on-device recognizer or a server (Groq).
 */
internal object WhisperNative {
    val loadError: Throwable? = UnsupportedOperationException("Local Whisper is not included in this build.")
    fun cpuSupported(): Boolean = false
}

class NativeWhisperRuntime(@Suppress("UNUSED_PARAMETER") context: Context) : WhisperRuntime {

    val dispatcher: CoroutineDispatcher = Dispatchers.Default

    override fun ensureLoaded(modelPath: String) {
        throw WhisperRuntimeException("Local Whisper is not included in this build.")
    }

    override fun transcribe(
        samples: FloatArray,
        language: String,
        audioCtx: Int,
        threads: Int,
        prompt: String,
    ): String = throw WhisperRuntimeException("Local Whisper is not included in this build.")

    override fun lastLanguage(): String? = null

    override fun abort() = Unit

    fun takeTimings(): WhisperTimings? = null

    fun isLoaded(modelPath: String): Boolean = false

    fun schedulingSummary(): String = "local Whisper not included"

    fun release() = Unit

    companion object {
        fun defaultThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    }
}
