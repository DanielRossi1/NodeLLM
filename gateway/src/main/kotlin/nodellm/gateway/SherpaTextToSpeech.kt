package nodellm.gateway

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * [TextToSpeech] over sherpa-onnx for the Supertonic family. [maximumThreads] caps CPU threads; [steps] is the number of
 * denoising steps (fewer is faster, more is cleaner), [maxChunkChars] the text length of one engine chunk: a short chunk delivers
 * the first audio sooner. One synthesis runs at a time on an engine; a second caller waits.
 */
class SherpaTextToSpeech(private val runtime: SherpaRuntime = SherpaRuntime(), val maximumThreads: Int = SpeechThreads.cap(),
                         steps: Int = DEFAULT_STEPS, private val maxChunkChars: Int = DEFAULT_CHUNK_CHARS,
                         private val cpuMask: Long = 0L, private val clock: () -> Long = System::nanoTime) : TextToSpeech {
    init { require(maximumThreads >= 1 && steps in 1..32 && maxChunkChars in 20..1000) { "Invalid synthesis settings" } }

    /** Denoising steps of the next synthesis; the benchmark changes it between calls on one loaded engine. */
    @Volatile var steps: Int = steps
        set(value) { require(value in 1..32) { "Invalid synthesis settings" }; field = value }

    private val running = ReentrantLock()
    @Volatile private var info: TtsModelInfo? = null
    @Volatile private var cancelled = false

    override val loaded: TtsModelInfo? get() = info
    override val threads: Int get() = maximumThreads

    fun load(id: String, files: SupertonicFiles) {
        runtime.loadSupertonic(files, maximumThreads, cpuMask)
        info = TtsModelInfo(id, runtime.speakers, runtime.sampleRate)
    }

    override fun synthesize(text: String, voiceId: Int, speed: Float, language: String, sink: PcmSink): TtsResult {
        require(text.isNotBlank()) { "No text to speak" }
        require(text.length <= TtsLimits.MAX_CHARS) { "The text is too long" }
        require(speed in 0.5f..2.0f) { "Unusable speaking rate" }
        require(language.matches(Regex("[a-z]{2,3}"))) { "Unknown language code" }
        val model = info ?: error("No voice model loaded")
        require(voiceId in 0 until model.voices.coerceAtLeast(1)) { "Unknown voice" }
        running.withLock {
            cancelled = false
            val started = clock()
            var samples = 0L
            var first = 0L
            val sinkTime = SinkTime(clock)
            val stopped = runtime.synthesize(text, language, voiceId, speed, steps, maxChunkChars) { chunk ->
                if (cancelled) return@synthesize false
                if (first == 0L) first = maxOf(1L, (clock() - started) / 1_000_000)
                samples += chunk.size
                sinkTime.measure { sink.accept(chunk, model.sampleRate) }
            }
            if (stopped || cancelled) throw TtsCancelled()
            // Time spent inside the sink (a player that blocks until the device has room) is playback, not synthesis: the real-time factor excludes it.
            return TtsResult(model.sampleRate, samples, first, (clock() - started - sinkTime.nanos) / 1_000_000)
        }
    }

    override fun cancel() { cancelled = true; runtime.cancel() }
    override fun close() { cancelled = true; runtime.close(); info = null }

    companion object {
        /** Sherpa's own default and the Standard quality (nodellm.core.TtsQuality). */
        const val DEFAULT_STEPS = 5
        /**
         * The engine's own default: its chunks end at sentence ends, so a text it receives is cut mid-phrase only when one sentence is longer than this. Callers hand it
         * sentence-sized texts ([SpeechChunks], the single chunk policy), so the first audio comes from the first sentence, not from a shorter engine chunk.
         */
        const val DEFAULT_CHUNK_CHARS = SpeechChunks.HARD_CHARS
    }
}

/** Builds and loads the engine for [ref]; the platform passes this as the holder's `create`. */
/** [threads] and [cpuMask] (0 = unrestricted) come from the platform's CPU topology; the denoising steps from the selected voice quality. */
fun sherpaSpeechFactory(threads: () -> Int = { SpeechThreads.cap() }, cpuMask: () -> Long = { 0L }): (ActiveTtsModelRef) -> TextToSpeech = { ref ->
    require(ref.manifest.family == "supertonic") { "Unsupported voice family" }
    SherpaTextToSpeech(maximumThreads = threads().coerceIn(1, SpeechThreads.MAXIMUM), steps = nodellm.core.TtsQuality.steps(ref.quality), cpuMask = cpuMask()).also { engine ->
        try {
            engine.load(ref.id, SupertonicFiles(ref.path("duration_predictor"), ref.path("text_encoder"), ref.path("vector_estimator"),
                ref.path("vocoder"), ref.path("config"), ref.path("unicode_indexer"), ref.path("voice_style")))
        } catch (error: Throwable) { engine.close(); throw error }
    }
}

/** Total time spent inside [measure] blocks, by the same [clock] as the synthesis: the time a blocking sink took, to be left out of the engine's speed. */
class SinkTime(private val clock: () -> Long) {
    var nanos = 0L; private set
    fun <T> measure(block: () -> T): T { val start = clock(); try { return block() } finally { nanos += clock() - start } }
}
