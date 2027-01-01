package app.amethyst.core.audio

import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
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

    /**
     * The same shape as [peaks], read from a 16-bit PCM WAV file in one streaming pass. Long
     * recordings saved before peaks were stored keep their waveform without fitting in memory.
     */
    fun peaksFromWav(file: File, bars: Int = DEFAULT_BARS): List<Float> {
        require(bars > 0) { "bars must be positive, was $bars" }
        val totalBytes = file.length()
        BufferedInputStream(file.inputStream(), 64 * 1024).use { input ->
            val header = readWavHeader(input, totalBytes)
            val bytesPerFrame = header.channels * 2
            val frames = header.dataBytes / bytesPerFrame
            if (frames == 0L) return List(bars) { FLOOR }
            // Tiny clips are cheaper to read whole; streaming is for the long recordings.
            if (frames < bars) return peaks(PcmAudio.fromWav(file.readBytes()), bars)

            val peaks = FloatArray(bars)
            var loudest = 0f
            val frameBytes = 64 * 1024 - (64 * 1024) % bytesPerFrame
            val buffer = ByteArray(frameBytes)
            var remaining = frames * bytesPerFrame
            var frameIndex = 0L
            var bar = 0
            var barEnd = barEndFor(bar, frames, bars)
            while (remaining > 0) {
                val want = minOf(remaining, buffer.size.toLong()).toInt()
                val read = readInto(input, buffer, want)
                if (read <= 0) break
                remaining -= read
                val count = read / bytesPerFrame
                for (i in 0 until count) {
                    val p = i * bytesPerFrame
                    val sample = ((buffer[p].toInt() and 0xFF) or
                        ((buffer[p + 1].toInt() and 0xFF) shl 8)).toShort()
                    val frame = frameIndex++
                    while (frame >= barEnd && bar < bars - 1) {
                        bar++
                        barEnd = barEndFor(bar, frames, bars)
                    }
                    val value = abs(sample.toInt() / 32768f)
                    if (value > peaks[bar]) peaks[bar] = value
                    if (value > loudest) loudest = value
                }
            }
            if (loudest <= 0f) return List(bars) { FLOOR }
            return peaks.map { max(FLOOR, it / loudest) }
        }
    }

    private fun barEndFor(bar: Int, frames: Long, bars: Int): Long =
        (((bar + 1).toLong() * frames) / bars).coerceIn(1L, frames)

    private data class WavHeader(val channels: Int, val dataBytes: Long)

    private fun readWavHeader(input: InputStream, totalBytes: Long): WavHeader {
        val riff = readExact(input, 12) ?: error("not a RIFF/WAVE file")
        require(riff.ascii(0, 4) == "RIFF" && riff.ascii(8, 4) == "WAVE") { "not a RIFF/WAVE file" }
        var format = 0
        var channels = 0
        var sampleRate = 0
        var bits = 0
        var position = 12L
        while (true) {
            val chunk = readExact(input, 8) ?: break
            position += 8
            val id = chunk.ascii(0, 4)
            val size = chunk.le32(4)
            when (id) {
                "fmt " -> {
                    if (size < 16) break
                    val fmt = readExact(input, 16) ?: break
                    position += 16
                    format = fmt.le16(0)
                    channels = fmt.le16(2)
                    sampleRate = fmt.le32(4).toInt()
                    bits = fmt.le16(14)
                    val rest = size - 16
                    skipFully(input, rest + (size and 1))
                    position += rest + (size and 1)
                }
                "data" -> {
                    require(format == 1 && bits == 16) { "only 16-bit PCM WAV is supported (format=$format, bits=$bits)" }
                    require(channels == 1 || channels == 2) { "only mono or stereo WAV is supported (channels=$channels)" }
                    require(sampleRate > 0) { "WAV has no sample rate" }
                    val available = (totalBytes - position).coerceAtLeast(0L)
                    val dataBytes = if (size > 0L) minOf(size, available) else 0L
                    return WavHeader(channels, dataBytes)
                }
                else -> {
                    val skip = size + (size and 1)
                    skipFully(input, skip)
                    position += skip
                }
            }
        }
        error("WAV has no data chunk")
    }

    private fun readInto(input: InputStream, buffer: ByteArray, count: Int): Int {
        var read = 0
        while (read < count) {
            val n = input.read(buffer, read, count - read)
            if (n < 0) break
            read += n
        }
        return read
    }

    private fun readExact(input: InputStream, count: Int): ByteArray? {
        val buffer = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(buffer, read, count - read)
            if (n < 0) return null
            read += n
        }
        return buffer
    }

    private fun skipFully(input: InputStream, bytes: Long) {
        var left = bytes
        val scratch = ByteArray(8 * 1024)
        while (left > 0) {
            val n = input.read(scratch, 0, minOf(left, scratch.size.toLong()).toInt())
            if (n < 0) return
            left -= n
        }
    }

    private fun ByteArray.ascii(offset: Int, length: Int): String =
        buildString(length) { for (i in 0 until length) append(this@ascii[offset + i].toInt().toChar()) }

    private fun ByteArray.le16(offset: Int): Int =
        (this[offset].toInt() and 0xFF) or ((this[offset + 1].toInt() and 0xFF) shl 8)

    private fun ByteArray.le32(offset: Int): Long =
        (this[offset].toLong() and 0xFF) or
            ((this[offset + 1].toLong() and 0xFF) shl 8) or
            ((this[offset + 2].toLong() and 0xFF) shl 16) or
            ((this[offset + 3].toLong() and 0xFF) shl 24)
}
