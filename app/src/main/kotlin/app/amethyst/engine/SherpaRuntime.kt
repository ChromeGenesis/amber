package app.amethyst.engine

import app.amethyst.core.engine.sherpa.TransducerRuntime
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Personal fork (ChromeGenesis): local Parakeet is not part of this build. sherpa-onnx and the
 * ONNX runtime it needs were removed to keep the APK and the build lean; recognition is
 * Android's on-device recognizer or a server (Groq).
 */
class SherpaRuntime : TransducerRuntime {

    val dispatcher: CoroutineDispatcher = Dispatchers.Default

    override fun ensureLoaded(modelDir: String) {
        throw IllegalStateException("Local Parakeet is not included in this build.")
    }

    override fun transcribe(samples: FloatArray): String =
        throw IllegalStateException("Local Parakeet is not included in this build.")

    fun isLoaded(modelDir: String): Boolean = false

    fun release() = Unit

    fun <T> whileUnloaded(block: () -> T): T = block()
}
