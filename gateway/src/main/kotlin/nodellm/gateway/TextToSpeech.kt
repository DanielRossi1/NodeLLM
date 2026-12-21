package nodellm.gateway

/** Receives synthesised audio while a call runs. Return false to stop the synthesis (barge-in, client gone). */
fun interface PcmSink {
    /** [samples] are mono floats in [-1, 1] at [sampleRate] Hz; the array is the sink's to keep. */
    fun accept(samples: FloatArray, sampleRate: Int): Boolean
}

/** What one finished synthesis produced; [firstAudioMillis] is the time from the call start to the first chunk (0 when none came); [processingMillis] is synthesis time without the time the sink blocked. */
data class TtsResult(val sampleRate: Int, val sampleCount: Long, val firstAudioMillis: Long, val processingMillis: Long) {
    val audioMillis: Long get() = if (sampleRate > 0) sampleCount * 1000 / sampleRate else 0
    /** Real-time factor: processing time divided by audio time; 0 when there is no audio. */
    val realTimeFactor: Double get() = if (audioMillis > 0) processingMillis.toDouble() / audioMillis else 0.0
}

/** The loaded voice model as clients may see it. */
data class TtsModelInfo(val id: String, val voices: Int, val sampleRate: Int)

/** Raised from [TextToSpeech.synthesize] when [TextToSpeech.cancel] or the sink stopped it; the voice chain ends at this stage. */
class TtsCancelled : RuntimeException("Speech synthesis cancelled")

/**
 * Text-to-speech runtime behind a narrow adapter (docs/tts-plan.md). One call is one self-contained job: text in, audio chunks
 * to a [PcmSink] while it runs, one [TtsResult] at the end; blocking, cancellable, CPU-thread capped. It knows nothing about queues,
 * users or the pipeline: a caller on the node submits it through the global priority queue ([TtsService]), after the language-model
 * job of the same turn completed.
 */
interface TextToSpeech : AutoCloseable {
    val loaded: TtsModelInfo?

    /** CPU threads one synthesis uses, for diagnostics; 0 when the engine does not say. */
    val threads: Int get() = 0

    /**
     * [voiceId] selects the speaker style, [speed] the speaking rate (1.0 normal), [language] a code such as "it".
     * Throws [TtsCancelled] after [cancel] or when the sink returned false, IllegalArgumentException for unusable input.
     */
    fun synthesize(text: String, voiceId: Int, speed: Float, language: String, sink: PcmSink): TtsResult

    /** Interrupts the running synthesis (or the next one to start) from any thread. */
    fun cancel()
}

/** Limits of one synthesis request. */
object TtsLimits {
    /** Longest text one request may carry; longer text is split by the caller into sentences and sent as separate requests. */
    const val MAX_CHARS = 4000
}
