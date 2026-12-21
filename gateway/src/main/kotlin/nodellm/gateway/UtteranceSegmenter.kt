package nodellm.gateway

/**
 * Parameters of [UtteranceSegmenter]. Audio is PCM16 mono at [SAMPLE_RATE]. Every value is documented in docs/speech.md
 * ("Voice activity detection") and the browser implementation uses the same numbers, so both cut the same utterances.
 */
object VadParameters {
    const val SAMPLE_RATE = 16_000
    const val FRAME_SAMPLES = 320                  // 20 ms
    const val INITIAL_FLOOR_DB = -60.0
    const val CALIBRATION_FRAMES = 10              // 200 ms: the first frames set the floor (mean level, at most CALIBRATION_CEILING_DB) and are never speech
    const val CALIBRATION_CEILING_DB = -40.0
    const val MINIMUM_FLOOR_DB = -90.0
    const val MARGIN_DB = 12.0                     // a frame is voiced above floor + margin ...
    const val ABSOLUTE_MINIMUM_DB = -56.0          // ... and above this level (far-field speech on a microphone without gain control is only 10-15 dB over a quiet room)
    const val FLOOR_FALL = 0.3                     // quiet frame below the floor: the floor drops quickly
    const val FLOOR_RISE = 0.02                    // quiet frame above the floor: the floor rises slowly
    const val STEADY_FRAMES = 250                  // 5 s of voiced frames with no gap: steady noise, not speech
    const val STEADY_RISE = 0.05
    const val START_FRAMES = 8                     // 160 ms of voiced frames confirm speech; shorter bursts (clicks) are ignored
    const val CONFIRM_FRAMES = 20                  // 400 ms of voiced frames confirm a barge-in: the shortest utterance that becomes a turn (HandsFreeSession.MINIMUM_VOICED_MILLIS)
    const val GAP_FRAMES = 5                       // unvoiced frames tolerated inside a candidate (100 ms)
    const val PREROLL_FRAMES = 15                  // 300 ms kept before the first voiced frame
    const val HANGOVER_FRAMES = 30                 // 600 ms of unvoiced frames end the utterance
    const val TAIL_FRAMES = 10                     // 200 ms of that silence stay at the end of the utterance
    const val MAXIMUM_FRAMES = 1000                // 20 s: longer speech is split

    /** The level in dBFS a frame must reach to count as voiced when the noise floor is [floorDb]. */
    fun voicedThresholdDb(floorDb: Double): Double = maxOf(floorDb + MARGIN_DB, ABSOLUTE_MINIMUM_DB)
}

sealed interface SegmenterEvent {
    /** Speech began (about 160 ms of voiced frames): a candidate only, it may still be a cough, a click or the room's echo. */
    data object SpeechStart : SegmenterEvent
    /** The speech reached [VadParameters.CONFIRM_FRAMES] voiced frames: the utterance will be long enough to become a turn, so this is the barge-in trigger. Once per utterance. */
    data object SpeechConfirmed : SegmenterEvent
    /** One final, immutable utterance. [split] is true when it was cut at the maximum length and speech continues. */
    class Utterance(val samples: ShortArray, val split: Boolean, val voicedFrames: Int = 0) : SegmenterEvent {
        /** Time of voiced frames in the utterance (not its length): what separates a sentence from a cough or a blip. */
        val voicedMillis: Int get() = voicedFrames * (VadParameters.FRAME_SAMPLES * 1000 / VadParameters.SAMPLE_RATE)
    }
}

/**
 * Energy-based voice activity detector and utterance segmenter. Deterministic: the same samples in any chunking give the
 * same events. Frames of 20 ms are scored by RMS level in dBFS against an adaptive noise floor; no platform types.
 * Not thread-safe; one capture thread feeds it.
 */
class UtteranceSegmenter {
    private var floorDb = VadParameters.INITIAL_FLOOR_DB
    private val carry = ShortArray(VadParameters.FRAME_SAMPLES)
    private var carried = 0
    private val preroll = ArrayDeque<ShortArray>()
    private val candidate = ArrayList<ShortArray>()
    private var candidateVoiced = 0
    private var gap = 0
    private var inSpeech = false
    private val segment = ArrayList<ShortArray>()
    private var segmentVoiced = 0
    /** True after a split: the speech goes on in the segment, and its end is reported even when the tail is short. */
    private var splitPending = false
    private var silence = 0
    private var voicedRun = 0
    private var calibrated = 0
    private var calibrationSum = 0.0

    /** The current noise floor estimate in dBFS (for diagnostics and checks). */
    val noiseFloorDb: Double get() = floorDb
    val speaking: Boolean get() = inSpeech

    fun reset() {
        floorDb = VadParameters.INITIAL_FLOOR_DB; carried = 0; preroll.clear(); candidate.clear(); candidateVoiced = 0; gap = 0
        inSpeech = false; segment.clear(); segmentVoiced = 0; splitPending = false; silence = 0; voicedRun = 0; calibrated = 0; calibrationSum = 0.0
    }

    /** Drops any partial utterance but keeps the learned noise floor; used after a turn was started or speech was interrupted. */
    fun discardPending() {
        carried = 0; preroll.clear(); candidate.clear(); candidateVoiced = 0; gap = 0; inSpeech = false; segment.clear(); segmentVoiced = 0; splitPending = false
        silence = 0; voicedRun = 0
    }

    fun accept(samples: ShortArray): List<SegmenterEvent> {
        val events = ArrayList<SegmenterEvent>()
        var offset = 0
        while (offset < samples.size) {
            val take = minOf(VadParameters.FRAME_SAMPLES - carried, samples.size - offset)
            samples.copyInto(carry, carried, offset, offset + take)
            carried += take; offset += take
            if (carried == VadParameters.FRAME_SAMPLES) { frame(carry.copyOf(), events); carried = 0 }
        }
        return events
    }

    private fun frame(samples: ShortArray, events: MutableList<SegmenterEvent>) {
        val level = levelDb(samples)
        if (calibrated < VadParameters.CALIBRATION_FRAMES) {
            calibrationSum += level
            if (++calibrated == VadParameters.CALIBRATION_FRAMES) floorDb = (calibrationSum / calibrated).coerceIn(VadParameters.MINIMUM_FLOOR_DB, VadParameters.CALIBRATION_CEILING_DB)
            remember(samples)
            return
        }
        val voiced = level >= VadParameters.voicedThresholdDb(floorDb)
        adaptFloor(level, voiced)
        if (inSpeech) inSegment(samples, voiced, events) else beforeSpeech(samples, voiced, events)
    }

    private fun adaptFloor(level: Double, voiced: Boolean) {
        voicedRun = if (voiced) voicedRun + 1 else 0
        val rate = when {
            voiced -> if (voicedRun > VadParameters.STEADY_FRAMES) VadParameters.STEADY_RISE else 0.0
            level < floorDb -> VadParameters.FLOOR_FALL
            else -> VadParameters.FLOOR_RISE
        }
        floorDb = (floorDb + rate * (level - floorDb)).coerceAtLeast(VadParameters.MINIMUM_FLOOR_DB)
    }

    private fun beforeSpeech(samples: ShortArray, voiced: Boolean, events: MutableList<SegmenterEvent>) {
        if (candidate.isEmpty() && !voiced) { remember(samples); return }
        candidate.add(samples)
        if (voiced) { candidateVoiced++; gap = 0 } else gap++
        if (candidateVoiced >= VadParameters.START_FRAMES) {
            segment.clear(); segment.addAll(preroll); segment.addAll(candidate)
            segmentVoiced = candidateVoiced; silence = gap
            preroll.clear(); candidate.clear(); candidateVoiced = 0; gap = 0; inSpeech = true
            events.add(SegmenterEvent.SpeechStart)
            if (segmentVoiced >= VadParameters.CONFIRM_FRAMES) events.add(SegmenterEvent.SpeechConfirmed)
        } else if (gap > VadParameters.GAP_FRAMES) {
            candidate.forEach(::remember); candidate.clear(); candidateVoiced = 0; gap = 0
        }
    }

    private fun remember(samples: ShortArray) {
        preroll.addLast(samples)
        while (preroll.size > VadParameters.PREROLL_FRAMES) preroll.removeFirst()
    }

    private fun inSegment(samples: ShortArray, voiced: Boolean, events: MutableList<SegmenterEvent>) {
        segment.add(samples)
        if (voiced) { segmentVoiced++; silence = 0; if (segmentVoiced == VadParameters.CONFIRM_FRAMES) events.add(SegmenterEvent.SpeechConfirmed) } else silence++
        if (silence >= VadParameters.HANGOVER_FRAMES) {
            val keep = (segment.size - maxOf(0, silence - VadParameters.TAIL_FRAMES)).coerceIn(0, segment.size)
            // A split part is always closed by its final tail, even a short one: nothing may wait for it in a later utterance.
            if (segmentVoiced >= VadParameters.START_FRAMES || splitPending) events.add(SegmenterEvent.Utterance(join(segment.subList(0, keep)), split = false, voicedFrames = segmentVoiced))
            segment.clear(); segmentVoiced = 0; splitPending = false; silence = 0; inSpeech = false
        } else if (segment.size >= VadParameters.MAXIMUM_FRAMES) {
            events.add(SegmenterEvent.Utterance(join(segment), split = true, voicedFrames = segmentVoiced))
            segment.clear(); segmentVoiced = 0; splitPending = true
            silence = 0 // the new segment starts empty: the silence counted so far belongs to the part just emitted
        }
    }

    private fun join(frames: List<ShortArray>): ShortArray {
        val out = ShortArray(frames.size * VadParameters.FRAME_SAMPLES)
        frames.forEachIndexed { index, frame -> frame.copyInto(out, index * VadParameters.FRAME_SAMPLES) }
        return out
    }

    companion object {
        /** RMS level of a PCM16 frame in dBFS, floored at -120 for digital silence. */
        fun levelDb(samples: ShortArray): Double = AudioLevel.dbfs(AudioLevel.sumSquares(samples), samples.size)
    }
}
