package nodellm.gateway

import kotlin.math.abs

/**
 * Edge padding of one synthesised chunk. The voice pads every call with about 0.6 s of digital silence at both ends (measured on Supertonic 3: 0.5-0.7 s lead, 0.6-0.7 s trail), so
 * chunks played back to back left 1.1-1.3 s holes in the middle of a sentence. [trim] cuts the padding down to a short, fixed breath: [LEAD_MILLIS] before the first audible sample
 * and [TRAIL_MILLIS] after the last one. Pure function, no state.
 */
object SpeechEdges {
    /** Samples below this (about -50 dBFS) are padding, not speech. */
    const val SILENCE = 0.003f
    const val LEAD_MILLIS = 40
    const val TRAIL_MILLIS = 140

    /** [samples] without the silent edges beyond the kept breath; the same array when nothing is cut; a chunk with no audible sample becomes just the breath. */
    fun trim(samples: FloatArray, sampleRate: Int): FloatArray {
        var first = 0
        while (first < samples.size && abs(samples[first]) < SILENCE) first++
        if (first == samples.size) return FloatArray(minOf(samples.size, sampleRate * (LEAD_MILLIS + TRAIL_MILLIS) / 1000))
        var last = samples.size - 1
        while (last > first && abs(samples[last]) < SILENCE) last--
        val from = maxOf(0, first - sampleRate * LEAD_MILLIS / 1000)
        val to = minOf(samples.size, last + 1 + sampleRate * TRAIL_MILLIS / 1000)
        return if (from == 0 && to == samples.size) samples else samples.copyOfRange(from, to)
    }
}

/** Applies [SpeechEdges.trim] to every chunk written to [inner]; everything else is forwarded. */
class EdgePlayer(private val inner: PcmPlayer) : PcmPlayer {
    override fun write(samples: FloatArray, sampleRate: Int): Boolean = inner.write(SpeechEdges.trim(samples, sampleRate), sampleRate)
    override fun finish() = inner.finish()
    override fun stop() = inner.stop()
    override fun close() = inner.close()
    override val failure: String? get() = inner.failure
}
