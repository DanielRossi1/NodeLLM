package nodellm.gateway

/** The loaded speech-to-text model as clients may see it. */
data class SpeechModelInfo(val id: String, val path: String, val multilingual: Boolean)

/** Final result of one transcription: STT never streams partial text, so the next stage consumes exactly this. */
data class Transcription(
    val text: String,
    /** Language code the model decoded in ("en"); empty when the engine reported none. */
    val language: String,
    /** Duration of the audio that was transcribed. */
    val durationMs: Long,
    /** Wall time spent inside the engine, excluding queue wait. */
    val processingMs: Long,
)

/** Raised from [SpeechToText.transcribe] when [SpeechToText.cancel] stopped it; the voice chain ends at this stage. */
class SpeechCancelled : RuntimeException("Transcription cancelled")

/**
 * Speech-to-text runtime behind a narrow adapter (docs/speech.md). One call is one self-contained job: immutable PCM in,
 * one final [Transcription] out, blocking, cancellable and CPU-thread capped. It knows nothing about queues, users or
 * the pipeline: a caller that runs it on the node submits it through the node's global priority queue (no side path),
 * so master and client requests are ordered by the same scheduler as every other job.
 */
interface SpeechToText : AutoCloseable {
    val loaded: SpeechModelInfo?

    /** CPU threads one transcription uses, for diagnostics; 0 when the engine does not say. */
    val threads: Int get() = 0

    /**
     * [pcm] is mono samples in [-1, 1] at [sampleRate] Hz (resampled to 16 kHz when different). [language] is a code
     * such as "it", or null to detect. Throws [SpeechCancelled] after [cancel], IllegalArgumentException for unusable audio.
     */
    fun transcribe(pcm: FloatArray, sampleRate: Int, language: String? = null, translate: Boolean = false): Transcription

    /**
     * Runs the loaded model once on synthetic audio, discarding the output, so lazily initialised state (VAD context, buffers, worker
     * threads) is not paid by the first real transcription. Blocking and interrupted by [cancel]; returns false when cancelled.
     * The default does nothing (an engine with no lazy state).
     */
    fun warm(): Boolean = true

    /** Interrupts the running transcription (or the next one to start) from any thread. */
    fun cancel()
}

/** Sample-format helpers shared by every STT caller. */
object Pcm {
    const val SPEECH_RATE = 16_000

    fun toFloat(samples: ShortArray): FloatArray = FloatArray(samples.size) { samples[it] / 32768f }

    /**
     * Converts [samples] from [from] to [to] Hz. Downsampling goes through [PcmDownsampler] (an anti-aliasing low-pass, so energy above the new Nyquist
     * frequency does not fold into the speech band); upsampling is linear interpolation. The same array is returned when the rates match.
     */
    fun resample(samples: FloatArray, from: Int, to: Int = SPEECH_RATE): FloatArray {
        require(from > 0 && to > 0) { "Sample rate must be positive" }
        if (from == to || samples.isEmpty()) return samples
        if (to < from) return PcmDownsampler(from, to).let { it.feed(samples) + it.finish() }
        val count = ((samples.size.toLong() * to) / from).toInt().coerceAtLeast(1)
        val ratio = from.toDouble() / to
        return FloatArray(count) { i ->
            val position = i * ratio
            val index = position.toInt().coerceAtMost(samples.size - 1)
            val next = (index + 1).coerceAtMost(samples.size - 1)
            val fraction = (position - index).toFloat()
            samples[index] * (1 - fraction) + samples[next] * fraction
        }
    }
}

/** Thread budget for node-side speech work, so a transcription never takes every core from the LLM. */
object SpeechThreads {
    const val MAXIMUM = 4

    /** At most half the cores and never more than 4; always at least one. */
    fun cap(cores: Int = Runtime.getRuntime().availableProcessors()): Int = (cores / 2).coerceIn(1, MAXIMUM)

    /**
     * The thread count of the platform: [override] (the master's setting, 0 = automatic) up to [MAXIMUM], else the
     * [performanceCores] of the CPU (the lowest-clock cluster is slower than waiting for it), at most [MAXIMUM].
     */
    /**
     * Voice synthesis threads: [override] up to [MAXIMUM], else one fewer than the performance cores (the last one stays free for the UI, the audio
     * thread and the language model). Measured on a 4-performance-core phone: 2, 3 and 4 threads are within 15 percent of each other, one thread is twice as
     * slow, six (spilling onto the efficiency cluster) is slower than three.
     */
    fun planSynthesis(override: Int, performanceCores: Int): Int = if (override > 0) override.coerceIn(1, MAXIMUM) else (performanceCores - 1).coerceIn(1, CONCURRENT_SYNTHESIS)

    /**
     * Automatic synthesis threads never exceed this: a spoken answer is synthesised while the language model still generates it (own audio lane in [JobEngine]), and the
     * thread count of the voice engine is fixed when it loads, so the cap that leaves the cores to the model applies always. Two threads are within 15 percent of
     * three or four (see above), so a standalone read-aloud loses little. The master's explicit setting still wins.
     */
    const val CONCURRENT_SYNTHESIS = 2

    fun plan(override: Int, performanceCores: Int): Int = if (override > 0) override.coerceIn(1, MAXIMUM) else performanceCores.coerceIn(1, MAXIMUM)
}
