package nodellm.gateway

/** Node-wide bounds for uploaded speech, shared by the HTTP body limit and the decoder so both adapters answer alike. */
object AudioLimits {
    /** Largest request body for an audio upload (multipart overhead included): 16 MiB, about 8.7 minutes of 16 kHz mono PCM16. */
    const val BODY_BYTES = 16 * 1024 * 1024
    /** Longest utterance the node transcribes in one job. */
    const val MAXIMUM_SECONDS = 600
    const val MAXIMUM_CHANNELS = 8
    const val MINIMUM_RATE = 8_000
    const val MAXIMUM_RATE = 192_000
    /** Formats the decoder understands; named in the 415 reply. */
    const val SUPPORTED = "WAV (RIFF) with PCM 16-bit, PCM 32-bit float or PCM 24-bit samples, 1 to 8 channels, 8 to 192 kHz"
}

/** The upload is not audio the node can decode. [unsupported] separates an unknown container (415) from damaged or oversized audio (400). */
class AudioRejected(message: String, val unsupported: Boolean = false) : IllegalArgumentException(message)

/** Mono samples in [-1, 1] at their own [sampleRate]; the speech engine resamples to 16 kHz. */
class DecodedAudio(val samples: FloatArray, val sampleRate: Int) {
    val durationMs: Long get() = samples.size * 1000L / sampleRate
}

/**
 * WAV decoding with no dependency. Other containers and codecs (MP3, M4A, Ogg, FLAC, WebM) are refused with
 * [AudioRejected.unsupported]: Android and the desktop host have no common decoder, so the web client records WAV
 * (see docs/speech.md). Channels are averaged to mono; the data chunk may be truncated by a streaming writer.
 */
object WavDecoder {
    private const val PCM = 1
    private const val FLOAT = 3
    private const val EXTENSIBLE = 0xFFFE

    fun decode(bytes: ByteArray, start: Int = 0, end: Int = bytes.size): DecodedAudio {
        require(start in 0..end && end <= bytes.size)
        if (end - start < 12 || !tag(bytes, start, "RIFF") || !tag(bytes, start + 8, "WAVE"))
            throw AudioRejected("Unsupported audio format. Supported: ${AudioLimits.SUPPORTED}.", unsupported = true)
        var format = -1; var channels = 0; var rate = 0; var bits = 0
        var position = start + 12
        while (position + 8 <= end) {
            val size = le32(bytes, position + 4).toLong() and 0xFFFF_FFFFL
            val body = position + 8
            if (tag(bytes, position, "fmt ")) {
                if (size < 16 || body + 16 > end) throw AudioRejected("The WAV format chunk is damaged.")
                format = le16(bytes, body); channels = le16(bytes, body + 2); rate = le32(bytes, body + 4); bits = le16(bytes, body + 14)
                if (format == EXTENSIBLE) {
                    if (size < 26 || body + 26 > end) throw AudioRejected("The WAV format chunk is damaged.")
                    format = le16(bytes, body + 24)
                }
            } else if (tag(bytes, position, "data")) {
                // A streaming writer may claim 0xFFFFFFFF bytes: the data runs to the end of the container.
                return samples(bytes, body, body + minOf(size, (end - body).toLong()).toInt(), format, channels, rate, bits)
            }
            if (size > end - body) throw AudioRejected("The WAV file is truncated: a chunk claims more bytes than the upload holds.")
            position = minOf(body + size + (size and 1), end.toLong()).toInt()
        }
        throw AudioRejected("The WAV file has no audio data.")
    }

    private fun samples(bytes: ByteArray, from: Int, to: Int, format: Int, channels: Int, rate: Int, bits: Int): DecodedAudio {
        if (format < 0) throw AudioRejected("The WAV file has no format chunk before its audio data.")
        val width = when {
            format == PCM && bits == 16 -> 2
            format == PCM && bits == 24 -> 3
            format == FLOAT && bits == 32 -> 4
            else -> throw AudioRejected("Unsupported WAV encoding (format $format, $bits-bit). Supported: ${AudioLimits.SUPPORTED}.", unsupported = true)
        }
        if (channels !in 1..AudioLimits.MAXIMUM_CHANNELS) throw AudioRejected("Unsupported channel count $channels. Supported: ${AudioLimits.SUPPORTED}.", unsupported = true)
        if (rate !in AudioLimits.MINIMUM_RATE..AudioLimits.MAXIMUM_RATE) throw AudioRejected("Unsupported sample rate $rate Hz. Supported: ${AudioLimits.SUPPORTED}.", unsupported = true)
        val frame = width * channels
        val frames = (to - from) / frame
        if (frames == 0) throw AudioRejected("The audio is empty.")
        if (frames.toLong() > AudioLimits.MAXIMUM_SECONDS.toLong() * rate) throw AudioRejected("The audio is longer than ${AudioLimits.MAXIMUM_SECONDS} seconds.")
        val out = FloatArray(frames)
        var at = from
        for (i in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) {
                sum += when (width) {
                    2 -> ((bytes[at].toInt() and 255) or (bytes[at + 1].toInt() shl 8)).toShort() / 32768f
                    3 -> (((bytes[at].toInt() and 255) or ((bytes[at + 1].toInt() and 255) shl 8) or (bytes[at + 2].toInt() shl 16)) / 8388608f)
                    else -> java.lang.Float.intBitsToFloat(le32(bytes, at)).let { if (it.isNaN()) 0f else it.coerceIn(-1f, 1f) }
                }
                at += width
            }
            out[i] = sum / channels
        }
        return DecodedAudio(out, rate)
    }

    private fun tag(bytes: ByteArray, at: Int, text: String) = (0 until 4).all { bytes[at + it] == text[it].code.toByte() }
    private fun le16(b: ByteArray, at: Int) = (b[at].toInt() and 255) or ((b[at + 1].toInt() and 255) shl 8)
    private fun le32(b: ByteArray, at: Int) = le16(b, at) or (le16(b, at + 2) shl 16)
}
