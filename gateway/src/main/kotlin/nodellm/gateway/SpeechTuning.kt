package nodellm.gateway

/**
 * whisper.cpp decoding and voice-activity settings (docs/speech.md, "Quality levers"). Each value is a named default; the
 * values were chosen from the whisper.cpp v1.9.6 VAD header and the defaults of its decoder, not from a measured WER run yet.
 * Changing one needs the WER protocol in docs/speech.md, not a guess.
 */
object SpeechTuning {
    /** Greedy decoding (whisper.cpp default; its temperature fallback stays on). */
    const val GREEDY_BEAM = 1
    /** Beam width used for the later A/B run (the usual reference value); not the default yet. */
    const val CANDIDATE_BEAM = 5
    const val MAX_BEAM = 8
    /** Encoder window defaults, from the Italian short-clip evaluation in docs/speech.md (host-measured, phone speed not yet). */
    const val WINDOW_MARGIN = 100
    const val WINDOW_MIN = 256
    const val SHORT_CLIP_MAX_SECONDS = 12f
    const val SHORT_CLIP_FALLBACK = true
}

/**
 * Silero VAD run by whisper.cpp before decoding (second-stage filter; the phone's energy segmenter still cuts utterances).
 * Defaults: threshold 0.5 is the Silero recommendation; a 250 ms minimum speech drops clicks; 300 ms of silence is needed
 * to end a segment so short pauses inside a sentence do not split it; 200 ms of padding keeps word onsets and offsets
 * that the 30 ms default clipped; 28 s maximum keeps each speech segment inside whisper's 30 s encoder window.
 */
data class SpeechVad(
    val threshold: Float = 0.5f,
    val minSpeechMs: Int = 250,
    val minSilenceMs: Int = 300,
    val speechPadMs: Int = 200,
    val maxSpeechSeconds: Float = 28f,
) {
    init {
        require(threshold in 0f..1f) { "VAD threshold must be between 0 and 1" }
        require(minSpeechMs >= 0 && minSilenceMs >= 0 && speechPadMs >= 0) { "VAD durations must not be negative" }
        require(maxSpeechSeconds > 0f) { "VAD maximum speech length must be positive" }
    }
}

/**
 * Encoder window of whisper (docs/speech.md, "Short utterances"). Whisper encodes 1500 positions of 20 ms (30 s) however short
 * the clip is. With [dynamic] on, a clip of at most [shortClipMaxSeconds] is encoded in `ceil(seconds * 50) + marginPositions`
 * positions (at least [minPositions], at most 1500) and decoded without timestamps as one segment and without temperature
 * fallback; longer clips keep the full window. [fixedPositions] > 0 forces one window size for every clip (evaluation only).
 * Turn [dynamic] off to get the unchanged full-window path.
 */
data class SpeechEncoderWindow(
    val dynamic: Boolean = true,
    val marginPositions: Int = SpeechTuning.WINDOW_MARGIN,
    val minPositions: Int = SpeechTuning.WINDOW_MIN,
    val shortClipMaxSeconds: Float = SpeechTuning.SHORT_CLIP_MAX_SECONDS,
    val temperatureFallback: Boolean = SpeechTuning.SHORT_CLIP_FALLBACK,
    val fixedPositions: Int = 0,
) {
    init {
        require(marginPositions >= 0) { "Window margin must not be negative" }
        require(minPositions in 0..FULL_POSITIONS) { "Window floor must be between 0 and $FULL_POSITIONS" }
        require(shortClipMaxSeconds >= 0f) { "Short clip limit must not be negative" }
        require(fixedPositions in 0..FULL_POSITIONS) { "Fixed window must be between 0 and $FULL_POSITIONS" }
    }

    /** Positions used for [samples] of 16 kHz audio; the same rule as native/stt/audio_ctx.h. */
    fun positionsFor(samples: Long): Int {
        if (fixedPositions > 0) return fixedPositions
        val seconds = samples.toDouble() / SAMPLE_RATE
        if (!dynamic || seconds > shortClipMaxSeconds) return FULL_POSITIONS
        return dynamicPositions(samples, marginPositions, minPositions)
    }

    companion object {
        const val FULL_POSITIONS = 1500
        const val SAMPLES_PER_POSITION = 320L
        private const val SAMPLE_RATE = 16_000.0

        /** ceil(samples / 320) + margin, clamped to [minPositions, 1500]. */
        fun dynamicPositions(samples: Long, margin: Int, minPositions: Int): Int {
            val positions = (samples + SAMPLES_PER_POSITION - 1) / SAMPLES_PER_POSITION
            return (positions + maxOf(margin, 0)).coerceIn(minOf(maxOf(minPositions, 0), FULL_POSITIONS).toLong(), FULL_POSITIONS.toLong()).toInt()
        }

        /** The unchanged path: whisper's full window and default decoding for every clip. */
        val FULL = SpeechEncoderWindow(dynamic = false)
    }
}

/**
 * Decoding settings for one speech engine. [vadModelPath] null turns VAD off (explicit, for ablations); a path enables the
 * Silero model at that file, which the platform must provide (the host passes build/stt-models/ggml-silero-v6.2.0.bin).
 */
data class SpeechDecoding(
    val beamSize: Int = SpeechTuning.GREEDY_BEAM,
    val vadModelPath: String? = null,
    val vad: SpeechVad = SpeechVad(),
    val window: SpeechEncoderWindow = SpeechEncoderWindow(),
) {
    init { require(beamSize in 1..SpeechTuning.MAX_BEAM) { "Beam size must be between 1 and ${SpeechTuning.MAX_BEAM}" } }
}
