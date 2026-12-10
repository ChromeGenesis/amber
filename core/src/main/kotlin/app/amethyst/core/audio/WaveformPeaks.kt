package app.amethyst.core.audio

import kotlin.math.abs
import kotlin.math.max

/**
 * The shape of a recording, for a waveform: [bars] peaks, each the loudest sample in its slice,
 * scaled so the loudest bar is 1.0. A quiet or silent recording keeps a low, even line rather
 * than collapsing to nothing. Pure and cheap: computed once when the audio is saved, then kept
 * in the history index.
 */
object WaveformPeaks {

    const val DEFAULT_BARS = 80

    /** The quiet floor a silent bar gets, so a waveform is still a line to aim at. */
    const val FLOOR = 0.04f

    fun peaks(audio: PcmAudio, bars: Int = DEFAULT_BARS): List<Float> {
        require(bars > 0) { "bars must be positive, was $bars" }
        val frames = audio.frameCount
        if (frames == 0) return List(bars) { FLOOR }
        val peaks = FloatArray(bars)
        var loudest = 0f
        for (bar in 0 until bars) {
            val start = (bar.toLong() * frames / bars).toInt()
            if (start >= frames) {
                peaks[bar] = FLOOR
                continue
            }
            val end = (((bar + 1).toLong() * frames / bars).toInt()).coerceIn(start + 1, frames)
            var peak = 0f
            for (frame in start until end) {
                val value = abs(audio.samples[frame * audio.channels].toInt() / 32768f)
                if (value > peak) peak = value
            }
            peaks[bar] = peak
            loudest = max(loudest, peak)
        }
        if (loudest <= 0f) return peaks.map { FLOOR }
        return peaks.map { max(FLOOR, it / loudest) }
    }
}
