package nodellm.gateway

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Streaming sample-rate converter from [inputRate] down to [outputRate] (mono PCM16) with an anti-aliasing low-pass: a Kaiser-windowed
 * sinc FIR, evaluated polyphase. The passband ends at [PASS_EDGE] of the output rate (7.2 kHz for 16 kHz output) and the stopband starts
 * at [STOP_EDGE] (8.8 kHz), where the Kaiser window gives at least [STOPBAND_DB] of attenuation, so energy above the output Nyquist
 * frequency does not fold into the speech band. The rational ratio is reduced by its gcd: 48 kHz to 16 kHz is 1 phase and a step of
 * 3 input samples, 44.1 kHz to 16 kHz is 160 phases and a step of 441. A ratio needing more than [MAX_PHASES] phases is rounded to the
 * nearest ratio on a grid of [MAX_PHASES] phases (an error below 0.05%). Equal rates pass the samples through; upsampling is refused.
 *
 * The filter is zero-phase (output sample n is centred on input time n * inputRate / outputRate), the stream starts by repeating its
 * first sample, and the last [halfTaps] input samples stay in the filter until more audio arrives. State is kept across [feed] calls,
 * so any chunking gives the same output as one call.
 */
class PcmDownsampler(val inputRate: Int, val outputRate: Int) {
    init { require(outputRate in 1..inputRate) { "cannot convert $inputRate Hz to $outputRate Hz" } }

    private val passthrough = inputRate == outputRate
    private val phases: Int
    private val step: Long // input position advance per output sample, in 1/[phases] input samples
    private val halfTaps: Int
    private val coefficients: Array<FloatArray> // [phase][tap]; tap j reads the input sample at (integer position - halfTaps + 1 + j)

    init {
        if (passthrough) { phases = 1; step = 1; halfTaps = 0; coefficients = emptyArray() } else {
            val divisor = gcd(inputRate, outputRate)
            var phaseCount = outputRate / divisor
            var stepCount = (inputRate / divisor).toLong()
            if (phaseCount > MAX_PHASES) { phaseCount = MAX_PHASES; stepCount = (inputRate.toDouble() * MAX_PHASES / outputRate).roundToInt().toLong() }
            phases = phaseCount; step = stepCount
            val transition = (STOP_EDGE - PASS_EDGE) * outputRate / inputRate // cycles per input sample
            val taps = ceil((STOPBAND_DB - 7.95) / (2.285 * 2 * PI * transition)).toInt().coerceAtLeast(8)
            halfTaps = (taps + 1) / 2
            val cutoff = 0.5 * outputRate / inputRate
            coefficients = Array(phases) { phase -> design(phase.toDouble() / phases, cutoff) }
        }
    }

    /** Input samples not yet released, from absolute index [base]; before the first sample, [halfTaps] copies of it. */
    private var history = DoubleArray(0)
    private var base = 0L
    private var started = false
    private var position = 0L // input position of the next output sample, in 1/[phases] input samples

    fun feed(samples: ShortArray, count: Int = samples.size): ShortArray {
        if (passthrough) return samples.copyOf(count)
        val out = process(count) { samples[it].toDouble() }
        return ShortArray(out.size) { out[it].roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort() }
    }

    /** The same conversion for float samples (any scale; the filter is linear), without rounding to 16 bits. */
    fun feed(samples: FloatArray): FloatArray {
        if (passthrough) return samples.copyOf()
        val out = process(samples.size) { samples[it].toDouble() }
        return FloatArray(out.size) { out[it].toFloat() }
    }

    /** Ends a one-shot conversion: releases the samples still held in the filter by continuing with the last sample repeated, so the output has the full length. */
    fun finish(): FloatArray {
        if (passthrough || !started) return FloatArray(0)
        val tail = history.last()
        val out = process(halfTaps) { tail }
        return FloatArray(out.size) { out[it].toFloat() }
    }

    private fun process(count: Int, read: (Int) -> Double): DoubleArray {
        if (count == 0) return DoubleArray(0)
        if (!started) {
            started = true; base = -halfTaps.toLong()
            val first = read(0)
            history = DoubleArray(halfTaps) { first }
        }
        val old = history.size
        history = history.copyOf(old + count)
        for (i in 0 until count) history[old + i] = read(i)
        val last = base + history.size - 1
        val out = DoubleArray(((last - position / phases) * phases / step).toInt().coerceAtLeast(0) + 2)
        var produced = 0
        val taps = 2 * halfTaps
        while (true) {
            val whole = position / phases
            if (whole + halfTaps > last) break
            val row = coefficients[(position % phases).toInt()]
            val first = (whole - halfTaps + 1 - base).toInt()
            var sum = 0.0
            for (j in 0 until taps) sum += row[j] * history[first + j]
            out[produced++] = sum
            position += step
        }
        val drop = (position / phases - halfTaps + 1 - base).toInt()
        if (drop > 0) { history = history.copyOfRange(drop, history.size); base += drop }
        return out.copyOf(produced)
    }

    /** One polyphase row: the low-pass impulse response (cutoff [cutoff] cycles per input sample) sampled at sub-sample [fraction], at unit DC gain. */
    private fun design(fraction: Double, cutoff: Double): FloatArray {
        val row = DoubleArray(2 * halfTaps)
        val beta = 0.1102 * (STOPBAND_DB - 8.7)
        val normaliser = besselI0(beta)
        var total = 0.0
        for (j in row.indices) {
            val t = (halfTaps - 1 - j) + fraction // output time minus tap time, in input samples
            val ratio = t / halfTaps
            val window = if (abs(ratio) >= 1.0) 0.0 else besselI0(beta * sqrt(1 - ratio * ratio)) / normaliser
            val argument = 2 * cutoff * t
            val sinc = if (abs(argument) < 1e-12) 1.0 else sin(PI * argument) / (PI * argument)
            row[j] = 2 * cutoff * sinc * window
            total += row[j]
        }
        return FloatArray(row.size) { (row[it] / total).toFloat() }
    }

    private fun besselI0(x: Double): Double {
        var sum = 1.0; var term = 1.0; var k = 1
        while (term > 1e-12 * sum) { val half = x / (2 * k); term *= half * half; sum += term; k++ }
        return sum
    }

    private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    companion object {
        /** Passband edge and stopband start as fractions of the output rate; the cutoff is halfway, at the output Nyquist frequency. */
        const val PASS_EDGE = 0.45
        const val STOP_EDGE = 0.55
        /** Stopband attenuation the window is designed for. */
        const val STOPBAND_DB = 70.0
        const val MAX_PHASES = 1024
    }
}
