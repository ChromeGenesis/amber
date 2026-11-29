package app.amethyst.core.audio

/**
 * A chunk of signed 16-bit PCM audio. The capture layer produces these; engines consume them.
 */
class PcmAudio(
    val samples: ShortArray,
    val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    val channels: Int = 1,
) {
    init {
        require(sampleRate > 0) { "sampleRate must be positive, was $sampleRate" }
        require(channels == 1 || channels == 2) { "only mono or stereo supported, was $channels" }
    }

    val frameCount: Int get() = samples.size / channels

    val durationMs: Long get() = frameCount * 1000L / sampleRate

    /** Loudness of the whole buffer, in the same units as [rms]. */
    fun rms(): Double = rms(samples, 0, samples.size)

    /**
     * Wraps the samples in a RIFF/WAVE container. STT HTTP endpoints want a real audio
     * file, not raw PCM, and a 44-byte header is cheaper than pulling in an encoder.
     */
    fun toWav(): ByteArray {
        val dataBytes = samples.size * 2
        val out = ByteArray(WAV_HEADER_SIZE + dataBytes)
        var p = 0

        fun ascii(s: String) {
            for (c in s) out[p++] = c.code.toByte()
        }

        fun le32(v: Int) {
            out[p++] = (v and 0xFF).toByte()
            out[p++] = ((v ushr 8) and 0xFF).toByte()
            out[p++] = ((v ushr 16) and 0xFF).toByte()
            out[p++] = ((v ushr 24) and 0xFF).toByte()
        }

        fun le16(v: Int) {
            out[p++] = (v and 0xFF).toByte()
            out[p++] = ((v ushr 8) and 0xFF).toByte()
        }

        val byteRate = sampleRate * channels * 2

        ascii("RIFF")
        le32(36 + dataBytes)
        ascii("WAVE")
        ascii("fmt ")
        le32(16)                 // PCM fmt chunk size
        le16(1)                  // audio format: PCM
        le16(channels)
        le32(sampleRate)
        le32(byteRate)
        le16(channels * 2)       // block align
        le16(16)                 // bits per sample
        ascii("data")
        le32(dataBytes)

        for (s in samples) {
            val v = s.toInt()
            out[p++] = (v and 0xFF).toByte()
            out[p++] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }

    companion object {
        /** What every supported STT model expects, so capture never has to resample. */
        const val DEFAULT_SAMPLE_RATE = 16_000
        const val WAV_HEADER_SIZE = 44

        /**
         * Reads a 16-bit PCM RIFF/WAVE file back into samples - the inverse of [toWav], for
         * recordings kept on disk between dictations. Chunks are walked rather than assumed at
         * fixed offsets, so a file written by another encoder with extra chunks still opens.
         */
        fun fromWav(bytes: ByteArray): PcmAudio {
            require(bytes.size >= 12 && bytes.ascii(0, 4) == "RIFF" && bytes.ascii(8, 4) == "WAVE") {
                "not a RIFF/WAVE file"
            }
            var format = 0
            var channels = 0
            var sampleRate = 0
            var bits = 0
            var data: ByteArray? = null
            var pos = 12
            while (pos + 8 <= bytes.size) {
                val id = bytes.ascii(pos, 4)
                val size = bytes.le32(pos + 4)
                val body = pos + 8
                if (size < 0 || body + size > bytes.size) break
                when (id) {
                    "fmt " -> {
                        if (size < 16) break
                        format = bytes.le16(body)
                        channels = bytes.le16(body + 2)
                        sampleRate = bytes.le32(body + 4).toInt()
                        bits = bytes.le16(body + 14)
                    }
                    "data" -> data = bytes.copyOfRange(body, body + size.toInt())
                }
                pos = body + size.toInt() + (size.toInt() and 1)
            }
            require(format == 1 && bits == 16) { "only 16-bit PCM WAV is supported (format=$format, bits=$bits)" }
            require(channels == 1 || channels == 2) { "only mono or stereo WAV is supported (channels=$channels)" }
            require(sampleRate > 0) { "WAV has no sample rate" }
            val payload = requireNotNull(data) { "WAV has no data chunk" }
            val samples = ShortArray(payload.size / 2) { i ->
                val lo = payload[i * 2].toInt() and 0xFF
                val hi = payload[i * 2 + 1].toInt() and 0xFF
                (lo or (hi shl 8)).toShort()
            }
            return PcmAudio(samples, sampleRate, channels)
        }

        private fun ByteArray.ascii(offset: Int, length: Int): String {
            val source = this
            return buildString(length) { for (i in 0 until length) append(source[offset + i].toInt().toChar()) }
        }

        private fun ByteArray.le16(offset: Int): Int =
            (this[offset].toInt() and 0xFF) or ((this[offset + 1].toInt() and 0xFF) shl 8)

        private fun ByteArray.le32(offset: Int): Long =
            (this[offset].toLong() and 0xFF) or
                ((this[offset + 1].toLong() and 0xFF) shl 8) or
                ((this[offset + 2].toLong() and 0xFF) shl 16) or
                ((this[offset + 3].toLong() and 0xFF) shl 24)

        fun rms(buffer: ShortArray, offset: Int = 0, length: Int = buffer.size - offset): Double {
            if (length <= 0) return 0.0
            var sum = 0.0
            for (i in offset until offset + length) {
                val v = buffer[i].toDouble()
                sum += v * v
            }
            return kotlin.math.sqrt(sum / length)
        }
    }
}
