package nodellm.gateway

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private fun tone(amplitude: Float, n: Int = 8000) = FloatArray(n) { (amplitude * sin(2 * PI * 220 * it / 16000)).toFloat() }
private fun rmsDb(x: FloatArray) = 20 * log10(sqrt(x.sumOf { it.toDouble() * it } / x.size))

/** Loudness of synthesised speech: boost toward the target capped at +12 dB, never attenuate, silence untouched, peak-safe, no limiter, consistent gain across the chunks of one reply. */
fun main() {
    val quiet = tone(0.03f) // about -33 dBFS RMS: needs more than the cap
    val boosted = LoudnessGain.apply(quiet, LoudnessGain.gainFor(quiet))
    check(rmsDb(boosted) - rmsDb(quiet) in 11.9..12.1) { "A very quiet chunk is boosted by the +12 dB cap, got ${rmsDb(boosted) - rmsDb(quiet)}" }
    val mid = tone(0.3f) // about -13.5 dBFS RMS: already at the target
    check(LoudnessGain.gainFor(mid) == 1f) { "A chunk at the target is left alone" }
    val soft = tone(0.1f) // about -23 dBFS (+7 dB; the peak stays near -13 dBFS)
    check(abs(rmsDb(LoudnessGain.apply(soft, LoudnessGain.gainFor(soft))) - LoudnessGain.TARGET_RMS_DB) < 0.3) { "A chunk within the cap reaches the target" }
    check(LoudnessGain.gainFor(FloatArray(100)) == 1f) { "Silence is not amplified" }
    val peaky = FloatArray(1000) { if (it % 100 == 0) 0.5f else 0.05f } // a high crest factor: the peak, not the level, limits the boost
    val peakyGain = LoudnessGain.gainFor(peaky)
    check(LoudnessGain.apply(peaky, peakyGain).maxOf { abs(it) } <= 10.0.pow(LoudnessGain.PEAK_CEILING_DB / 20).toFloat() + 1e-4f) { "A boosted peak stays at or under the ceiling" }
    check(peakyGain > 1.5f) { "The peak cap still boosts when there is headroom, got $peakyGain" }
    check(LoudnessGain.gainFor(floatArrayOf(1f, 0.9f, -1f)) == 1f) { "A chunk at full scale is never attenuated nor boosted" }
    val seen = mutableListOf<FloatArray>()
    val player = GainPlayer(object : PcmPlayer {
        override fun write(samples: FloatArray, sampleRate: Int): Boolean { seen += samples; return true }
        override fun finish() {}
        override fun stop() {}
        override fun close() {}
    })
    player.write(tone(0.1f), 16000) // gain about +5 dB
    player.write(tone(0.02f), 16000) // would get +12 dB alone: must not rise above the first chunk's gain
    player.write(tone(0.4f), 16000) // own gain 1.0: lowers the reply's gain from here on
    player.write(tone(0.1f), 16000)
    val first = rmsDb(seen[0]) - rmsDb(tone(0.1f))
    check(abs(rmsDb(seen[1]) - rmsDb(tone(0.02f)) - first) < 0.05) { "A later quiet chunk keeps the first chunk's gain, got ${rmsDb(seen[1]) - rmsDb(tone(0.02f))} vs $first" }
    check(abs(rmsDb(seen[3]) - rmsDb(tone(0.1f))) < 0.05) { "After a loud chunk the gain only stays lower (1.0), got ${rmsDb(seen[3]) - rmsDb(tone(0.1f))}" }
    println("LoudnessGainChecks ok")
}
