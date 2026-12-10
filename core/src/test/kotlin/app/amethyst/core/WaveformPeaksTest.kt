package app.amethyst.core

import app.amethyst.core.audio.PcmAudio
import app.amethyst.core.audio.WaveformPeaks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WaveformPeaksTest {

    @Test
    fun `the loudest bar is one and a silent recording keeps a line`() {
        val audio = PcmAudio(shortArrayOf(0, 16_384, -16_384, 32_767, 0, -32_767, 0, 0))
        val peaks = WaveformPeaks.peaks(audio, bars = 4)
        assertEquals(4, peaks.size)
        assertEquals(1f, peaks.max())
        assertTrue(peaks.all { it in 0f..1f })
        val silent = WaveformPeaks.peaks(PcmAudio(ShortArray(1_000)), bars = 8)
        assertEquals(List(8) { WaveformPeaks.FLOOR }, silent)
    }

    @Test
    fun `every bar gets a slice, also when there are fewer frames than bars`() {
        val audio = PcmAudio(shortArrayOf(1_000, -1_000, 2_000))
        val peaks = WaveformPeaks.peaks(audio, bars = 10)
        assertEquals(10, peaks.size)
        assertTrue(peaks.all { it >= WaveformPeaks.FLOOR })
    }
}
