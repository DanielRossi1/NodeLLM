package nodellm.gateway

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Deterministic loudness for synthesised speech: the neural voices come out at about -20..-23 dBFS RMS with peaks 7..9 dB below full scale, far below what a phone speaker needs even
 * with the media volume at its maximum. [gainFor] aims an utterance's speech level at [TARGET_RMS_DB] with at most [MAX_GAIN_DB] of boost, and never more than brings the chunk's
 * own peak to [PEAK_CEILING_DB]: the gain is a plain linear factor, so the waveform is never compressed or clipped (no limiter, no distortion); a chunk whose peaks stop the boost simply
 * ends a little quieter than the target. Pure functions, no state.
 */
object LoudnessGain {
    const val TARGET_RMS_DB = -16.0
    const val MAX_GAIN_DB = 12.0
    /** Highest peak after the gain, in dBFS: 1 dB of headroom for the DAC and the resampler of the audio path. */
    const val PEAK_CEILING_DB = -1.0
    /** Samples below this (about -40 dBFS) are pauses and breaths, not speech: they do not count toward the level. */
    private const val ACTIVE_FLOOR = 0.01f

    /** Linear gain that brings the active-speech RMS of [samples] to [TARGET_RMS_DB], from 1.0 (never attenuates) to +[MAX_GAIN_DB], without the peak passing [PEAK_CEILING_DB]; 1.0 for silence. */
    fun gainFor(samples: FloatArray): Float {
        var sum = 0.0
        var count = 0
        var peak = 0f
        for (s in samples) { val a = abs(s); if (a > peak) peak = a; if (a >= ACTIVE_FLOOR) { sum += s.toDouble() * s; count++ } }
        if (count == 0) return 1f
        val rmsDb = 20 * log10(sqrt(sum / count))
        val wanted = (TARGET_RMS_DB - rmsDb).coerceIn(0.0, MAX_GAIN_DB)
        val allowed = if (peak > 0f) PEAK_CEILING_DB - 20 * log10(peak.toDouble()) else MAX_GAIN_DB
        return 10.0.pow(min(wanted, max(allowed, 0.0)) / 20).toFloat()
    }

    /** [samples] times [gain]. Returns a new array. */
    fun apply(samples: FloatArray, gain: Float): FloatArray = FloatArray(samples.size) { samples[it] * gain }
}

/**
 * Applies [LoudnessGain] to one spoken answer: the gain comes from the first chunk, and a later chunk only lowers it (when its own boost would be smaller, or its peak would pass the ceiling), never raises it,
 * so the level cannot pump from chunk to chunk and no chunk can exceed the peak ceiling.
 */
class GainPlayer(private val inner: PcmPlayer) : PcmPlayer {
    private var gain = Float.NaN

    override fun write(samples: FloatArray, sampleRate: Int): Boolean {
        val own = LoudnessGain.gainFor(samples)
        gain = if (gain.isNaN()) own else min(gain, own)
        return inner.write(LoudnessGain.apply(samples, gain), sampleRate)
    }

    override fun finish() = inner.finish()
    override fun stop() = inner.stop()
    override fun close() = inner.close()
}
