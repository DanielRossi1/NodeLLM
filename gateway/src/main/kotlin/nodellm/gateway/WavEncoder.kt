package nodellm.gateway

import java.io.ByteArrayOutputStream

/** 16-bit little-endian mono PCM and the WAV container around it. Samples outside [-1, 1] are clipped, not wrapped. */
object WavEncoder {
    const val HEADER_BYTES = 44

    fun pcm16(samples: FloatArray, into: ByteArrayOutputStream) {
        val bytes = ByteArray(samples.size * 2)
        samples.forEachIndexed { index, sample ->
            val value = (if (sample.isNaN()) 0f else sample.coerceIn(-1f, 1f)).let { Math.round(it * 32767f) }
            bytes[2 * index] = (value and 0xFF).toByte()
            bytes[2 * index + 1] = ((value shr 8) and 0xFF).toByte()
        }
        into.write(bytes)
    }

    /** The RIFF/WAVE header of [dataBytes] bytes of mono 16-bit PCM at [sampleRate] Hz. */
    fun header(sampleRate: Int, dataBytes: Int): ByteArray {
        require(sampleRate > 0 && dataBytes >= 0 && dataBytes <= Int.MAX_VALUE - HEADER_BYTES) { "Invalid WAV parameters" }
        val out = ByteArrayOutputStream(HEADER_BYTES)
        fun text(value: String) = out.write(value.toByteArray(Charsets.US_ASCII))
        fun int(value: Int) { for (shift in 0..24 step 8) out.write((value shr shift) and 0xFF) }
        fun short(value: Int) { out.write(value and 0xFF); out.write((value shr 8) and 0xFF) }
        text("RIFF"); int(36 + dataBytes); text("WAVE"); text("fmt "); int(16); short(1); short(1); int(sampleRate); int(sampleRate * 2); short(2); short(16)
        text("data"); int(dataBytes)
        return out.toByteArray()
    }

    fun wav(sampleRate: Int, pcm: ByteArray): ByteArray = header(sampleRate, pcm.size) + pcm
}
