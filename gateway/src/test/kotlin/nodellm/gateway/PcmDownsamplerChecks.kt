package nodellm.gateway

import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

private fun tone(rate: Int, hz: Double, seconds: Int = 1, amplitude: Double = 8000.0) =
    ShortArray(rate * seconds) { Math.round(amplitude * sin(2 * PI * hz * it / rate)).toInt().toShort() }

/** RMS of the steady part of [samples] (the filter's edges are skipped). */
private fun rms(samples: ShortArray): Double {
    val body = samples.copyOfRange(400, samples.size - 400)
    return sqrt(body.sumOf { it.toDouble() * it } / body.size)
}

private fun gainDb(rate: Int, hz: Double, output: Int = 16_000): Double {
    val input = tone(rate, hz)
    return 20 * log10(rms(PcmDownsampler(rate, output).feed(input)) / rms(input))
}

/** Downsampling for capture routes whose native rate is not 16 kHz: anti-aliasing, level, chunk independence and pass-through. */
fun main() {
    for (rate in listOf(48_000, 44_100)) {
        val pass = gainDb(rate, 1_000.0)
        check(kotlin.math.abs(pass) < 0.5) { "A 1 kHz tone passes from $rate Hz with under 0.5 dB loss, got $pass dB" }
        val speechTop = gainDb(rate, 6_500.0)
        check(speechTop > -1.0) { "6.5 kHz stays in the passband from $rate Hz, got $speechTop dB" }
        for (alias in listOf(12_000.0, 18_000.0, 23_000.0)) {
            val stop = gainDb(rate, alias)
            check(stop < -50.0) { "$alias Hz is attenuated at least 50 dB from $rate Hz, got $stop dB" }
        }
    }
    val whole = PcmDownsampler(48_000, 16_000).feed(tone(48_000, 440.0))
    check(whole.size in 15_950..16_000) { "One second at 48 kHz gives about one second at 16 kHz, got ${whole.size}" }
    val peak = whole.maxOf { it.toInt() }
    check(peak in 7_900..8_100) { "A 440 Hz tone keeps its level, peak $peak" }

    for ((rate, chunk) in listOf(48_000 to 1_917, 44_100 to 1_103, 48_000 to 1)) {
        val input = tone(rate, 700.0) + tone(rate, 3_100.0, amplitude = 3000.0).let { ShortArray(rate) { i -> it[i] } }
        val sample = if (chunk == 1) input.copyOf(3_000) else input
        val one = PcmDownsampler(rate, 16_000).feed(sample)
        val chunked = PcmDownsampler(rate, 16_000)
        val joined = ArrayList<Short>()
        var at = 0
        while (at < sample.size) { val n = minOf(chunk, sample.size - at); joined.addAll(chunked.feed(sample.copyOfRange(at, at + n)).toList()); at += n }
        check(joined.toShortArray().contentEquals(one)) { "Chunking ($chunk samples at $rate Hz) does not change the output: ${joined.size} vs ${one.size}" }
    }

    val fractional = PcmDownsampler(44_100, 16_000).feed(ShortArray(44_100) { 1000 })
    check(fractional.size in 15_950..16_001 && fractional.all { kotlin.math.abs(it - 1000) <= 1 }) { "A fractional ratio keeps a constant signal and the length" }
    val odd = PcmDownsampler(47_999, 16_000).feed(ShortArray(48_000) { 1000 })
    check(odd.size in 15_900..16_001 && odd.all { kotlin.math.abs(it - 1000) <= 1 }) { "A ratio beyond the phase grid still converts" }
    val same = ShortArray(640) { it.toShort() }
    check(PcmDownsampler(16_000, 16_000).feed(same).contentEquals(same)) { "Equal rates pass through" }
    check(runCatching { PcmDownsampler(8_000, 16_000) }.isFailure) { "Upsampling is refused" }
    println("PCM downsampler checks passed: passband, stopband >= 50 dB, level, chunking, fractional ratio, pass-through")
}
