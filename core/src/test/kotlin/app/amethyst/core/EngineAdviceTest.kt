package app.amethyst.core

import app.amethyst.core.engine.EngineAdvice
import app.amethyst.core.engine.EngineOption
import app.amethyst.core.engine.PhoneFacts
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EngineAdviceTest {

    @Test
    fun `this build recommends a server only`() {
        // Personal fork: the native Whisper/Parakeet engines are not in the APK, so the
        // introduction must not suggest a model this build cannot run.
        val advice = EngineAdvice.recommend(
            PhoneFacts(totalRamMb = 8_000, freeStorageMb = 4_000, whisperCpu = true, androidOnDevice = true),
        )
        assertEquals(EngineOption.SERVER, advice.recommended)
        assertTrue(advice.others.isEmpty())
    }
}
