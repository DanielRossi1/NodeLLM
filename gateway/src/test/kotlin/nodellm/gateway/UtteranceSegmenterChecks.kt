package nodellm.gateway

import kotlin.math.PI
import kotlin.math.sin
import nodellm.gateway.SyntheticPcm.noise
import nodellm.gateway.SyntheticPcm.seconds
import nodellm.gateway.SyntheticPcm.silence
import nodellm.gateway.SyntheticPcm.speech
import nodellm.gateway.SyntheticPcm.frames

/** Deterministic synthetic PCM16 at 16 kHz for the VAD checks (the same generators are mirrored in the browser checks). */
internal object SyntheticPcm {
    private const val RATE = VadParameters.SAMPLE_RATE
    fun frames(count: Int) = count * VadParameters.FRAME_SAMPLES
    fun silence(samples: Int) = ShortArray(samples)
    /** Uniform pseudo-random noise in [-amplitude, amplitude] (linear congruential generator, fixed seed). */
    fun noise(samples: Int, amplitude: Int, seed: Long = 12345): ShortArray {
        var state = seed
        return ShortArray(samples) { state = (state * 1103515245L + 12345L) and 0x7fffffffL; (((state shr 8) % (2L * amplitude + 1)) - amplitude).toInt().toShort() }
    }
    /** Voiced-speech-like signal: 150 Hz with harmonics, 4 Hz syllable modulation that dips (never to zero for long), plus light noise. */
    fun speech(samples: Int, amplitude: Int = 6000): ShortArray {
        val hiss = noise(samples, 40, 99)
        return ShortArray(samples) { i ->
            val t = i.toDouble() / RATE
            val voice = sin(2 * PI * 150 * t) + 0.5 * sin(2 * PI * 300 * t) + 0.3 * sin(2 * PI * 450 * t)
            val envelope = 0.55 + 0.45 * sin(2 * PI * 4 * t)
            (amplitude * 0.6 * envelope * voice + hiss[i]).toInt().coerceIn(-32768, 32767).toShort()
        }
    }
    fun seconds(value: Double) = (value * RATE).toInt() / VadParameters.FRAME_SAMPLES * VadParameters.FRAME_SAMPLES
}

private fun feed(segmenter: UtteranceSegmenter, signal: ShortArray, chunk: Int = VadParameters.FRAME_SAMPLES): List<SegmenterEvent> {
    val events = ArrayList<SegmenterEvent>()
    var at = 0
    while (at < signal.size) { val end = minOf(signal.size, at + chunk); events += segmenter.accept(signal.copyOfRange(at, end)); at = end }
    return events
}

private fun List<SegmenterEvent>.utterances() = filterIsInstance<SegmenterEvent.Utterance>()
private fun List<SegmenterEvent>.starts() = count { it is SegmenterEvent.SpeechStart }

fun main() {
    val quiet = SyntheticPcm.noise(SyntheticPcm.seconds(1.0), 30)

    run {

        // Silence and low noise never produce speech.
        check(feed(UtteranceSegmenter(), silence(seconds(5.0))).isEmpty()) { "silence" }
        check(feed(UtteranceSegmenter(), noise(seconds(10.0), 30)).isEmpty()) { "quiet noise" }
        check(feed(UtteranceSegmenter(), noise(seconds(10.0), 600)).isEmpty()) { "loud steady noise from the start sets the floor and is not speech" }

        // One burst of speech in noise: one start, one utterance with pre-roll and a short tail.
        run {
            val signal = quiet + quiet + speech(seconds(2.0)) + noise(seconds(2.0), 30, 7)
            val events = feed(UtteranceSegmenter(), signal)
            check(events.starts() == 1 && events.utterances().size == 1) { "one speech burst: ${events.size}" }
            check(events.first() is SegmenterEvent.SpeechStart && events.last() is SegmenterEvent.Utterance)
            check(events.count { it is SegmenterEvent.SpeechConfirmed } == 1) { "a long burst is confirmed once" }
            val blip = feed(UtteranceSegmenter(), quiet + quiet + speech(seconds(0.3)) + noise(seconds(2.0), 30, 7))
            check(blip.starts() == 1 && blip.none { it is SegmenterEvent.SpeechConfirmed }) { "a 300 ms blip starts but is never confirmed (no barge-in)" }
            val utterance = events.utterances().single()
            val seconds = utterance.samples.size / 16000.0
            check(!utterance.split && seconds in 2.3..2.7) { "2 s of speech + 0.3 s pre-roll + 0.2 s tail, got $seconds" }
            val head = utterance.samples.copyOfRange(0, VadParameters.PREROLL_FRAMES * VadParameters.FRAME_SAMPLES - 640)
            check(UtteranceSegmenter.levelDb(head) < -55) { "the pre-roll is the noise before the speech" }
            check(UtteranceSegmenter.levelDb(utterance.samples.copyOfRange(utterance.samples.size / 2 - 1600, utterance.samples.size / 2 + 1600)) > -30)
        }

        // Short clicks are ignored: 7 voiced frames never start, 8 do.
        run {
            val click = { frames: Int -> quiet + quiet + speech(frames(frames)) + noise(seconds(2.0), 30, 3) }
            check(feed(UtteranceSegmenter(), click(2)).isEmpty() && feed(UtteranceSegmenter(), click(7)).isEmpty()) { "clicks of 40 ms to 140 ms are ignored" }
            check(feed(UtteranceSegmenter(), click(8)).utterances().size == 1) { "160 ms is the minimum speech" }
            val spaced = quiet + quiet + speech(frames(4)) + noise(seconds(0.5), 30, 5) + speech(frames(4)) + noise(seconds(2.0), 30, 6)
            check(feed(UtteranceSegmenter(), spaced).isEmpty()) { "two clicks 500 ms apart do not add up" }
        }

        // Pauses: 400 ms inside speech stays one utterance, 900 ms makes two.
        run {
            fun twice(pause: Double) = quiet + quiet + speech(seconds(1.0)) + noise(seconds(pause), 30, 11) + speech(seconds(1.0)) + noise(seconds(2.0), 30, 12)
            check(feed(UtteranceSegmenter(), twice(0.4)).utterances().size == 1) { "short pause" }
            check(feed(UtteranceSegmenter(), twice(0.9)).utterances().size == 2) { "long pause" }
        }

        // Long speech is split at the maximum length; every part is marked and the last one is not.
        run {
            val events = feed(UtteranceSegmenter(), quiet + quiet + speech(seconds(45.0)) + noise(seconds(2.0), 30, 13))
            val parts = events.utterances()
            check(parts.size == 3 && parts.map { it.split } == listOf(true, true, false)) { "45 s splits as 20 + 20 + rest: ${parts.map { it.samples.size / 16000.0 to it.split }}" }
            check(parts[0].samples.size == VadParameters.MAXIMUM_FRAMES * VadParameters.FRAME_SAMPLES)
            check(events.starts() == 1) { "one confirmed start for continuous speech" }
        }

        // Determinism: any chunking of the same signal gives the same events and bytes.
        run {
            val signal = quiet + quiet + speech(seconds(1.5)) + noise(seconds(1.5), 30, 17) + speech(seconds(1.0)) + noise(seconds(1.5), 30, 18)
            val reference = feed(UtteranceSegmenter(), signal)
            for (chunk in listOf(1, 97, 321, 1000, 4096)) {
                val other = feed(UtteranceSegmenter(), signal, chunk)
                check(other.size == reference.size) { "chunk $chunk: event count" }
                reference.zip(other).forEach { (a, b) ->
                    check(a::class == b::class)
                    if (a is SegmenterEvent.Utterance && b is SegmenterEvent.Utterance) check(a.samples.contentEquals(b.samples) && a.split == b.split) { "chunk $chunk: samples" }
                }
            }
            check(reference.utterances().size == 2)
        }

        // Far-field speech without gain control (about -50 dBFS RMS over a -66 dBFS room) is voiced: the absolute minimum must not hide it.
        run {
            val segmenter = UtteranceSegmenter()
            val events = feed(segmenter, quiet + quiet + speech(seconds(1.5), 320) + noise(seconds(1.5), 30, 31))
            check(events.starts() == 1 && events.utterances().size == 1) { "quiet speech is detected: starts=${events.starts()} floor=${segmenter.noiseFloorDb}" }
            check(VadParameters.voicedThresholdDb(-66.0) < -50.0 && VadParameters.voicedThresholdDb(-90.0) == VadParameters.ABSOLUTE_MINIMUM_DB) { "threshold follows the floor, bounded below" }
        }

        // Adaptive floor: noise that becomes steadily louder is first taken for speech, then adapted to and ends.
        run {
            val segmenter = UtteranceSegmenter()
            val events = feed(segmenter, quiet + quiet + noise(seconds(14.0), 700, 21) + noise(seconds(2.0), 700, 22))
            check(!segmenter.speaking && segmenter.noiseFloorDb > -48) { "the floor follows steady noise: ${segmenter.noiseFloorDb} dB, speaking=${segmenter.speaking}" }
            check(events.utterances().size <= 1)
            // Speech on top of the adapted noise is detected again.
            val again = feed(segmenter, speech(seconds(1.5), 12000) + noise(seconds(2.0), 700, 23))
            check(again.utterances().size == 1) { "speech over adapted noise: ${again.map { it::class.simpleName }}" }
        }

        // Digital silence is detected for the privacy-setting message after 2 s of zeros following signal (hands-free: 20 s), not before,
        // and any real sample resets it. Before the route ever delivered signal the longer 6 s bound applies.
        run {
            val watch = DigitalSilenceWatch()
            check(!watch.feed(shortArrayOf(3)) && !watch.feed(silence(DigitalSilenceWatch.LIMIT_SAMPLES.toInt() - 1)) && watch.feed(silence(1)))
            val handsFree = DigitalSilenceWatch(DigitalSilenceWatch.HANDS_FREE_LIMIT_SAMPLES)
            check(!handsFree.feed(shortArrayOf(3)) && !handsFree.feed(silence(DigitalSilenceWatch.HANDS_FREE_LIMIT_SAMPLES.toInt() - 1)) && handsFree.feed(silence(1)))
            val fresh = DigitalSilenceWatch()
            check(!fresh.feed(silence(DigitalSilenceWatch.BEFORE_SIGNAL_SAMPLES.toInt() - 1)) && fresh.feed(silence(1))) { "no signal yet: the longer bound" }
            val other = DigitalSilenceWatch()
            check(!other.feed(silence(30000)) && !other.feed(shortArrayOf(0, 1, 0)) && !other.feed(silence(30000)))
        }

        // discardPending forgets a partial utterance and keeps the floor.
        run {
            val segmenter = UtteranceSegmenter()
            feed(segmenter, quiet + quiet + speech(seconds(1.0)))
            check(segmenter.speaking); val floor = segmenter.noiseFloorDb
            segmenter.discardPending()
            check(!segmenter.speaking && segmenter.noiseFloorDb == floor)
        }
    }
    // A split part is closed by a final utterance even when the speech tail is too short to count as speech on its own:
    // nothing is left pending for the next utterance. Swept over tail lengths around the 20 s split point.
    run {
        var splits = 0
        for (tenths in 200..204) for (extra in 0..4) {
            val speechSeconds = tenths / 10.0 + extra * 0.02
            val events = feed(UtteranceSegmenter(), quiet + quiet + speech(seconds(speechSeconds)) + quiet)
            val parts = events.utterances()
            if (parts.any { it.split }) {
                splits++
                check(!parts.last().split) { "speech of $speechSeconds s: a split part is closed by a final utterance" }
            }
        }
        check(splits > 0) { "the sweep reaches the split point" }
    }
    // Speech that ends within the last 0.6 s before the 20 s split: the split must not carry the silence count into the next segment (negative cut, subList failure).
    run {
        for (tenths in 1900..2000 step 2) {
            val speechSeconds = tenths / 100.0
            val parts = try { feed(UtteranceSegmenter(), quiet + quiet + speech(seconds(speechSeconds)) + quiet + quiet).utterances() }
                catch (error: RuntimeException) { throw IllegalStateException("speech of $speechSeconds s threw $error") }
            check(parts.isNotEmpty() && !parts.last().split) { "speech of $speechSeconds s: closed by a final utterance" }
        }
    }
    println("UtteranceSegmenterChecks OK")
}
