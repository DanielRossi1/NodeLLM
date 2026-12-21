package nodellm.gateway

import java.io.ByteArrayOutputStream
import java.util.Locale

/** One point of the synthesis sweep: denoising [steps], ONNX Runtime [threads], and the CPUs the engine is confined to ([cpuMask] 0 = unrestricted, [pin] names the set). */
data class TtsBenchConfig(val steps: Int, val threads: Int, val cpuMask: Long, val pin: String) {
    val label: String get() = "s$steps-t$threads-$pin"
}

/** The median of [reps] measured syntheses of one text under one config (the warm-up is not counted). */
data class TtsBenchResult(val config: TtsBenchConfig, val textId: String, val chars: Int, val reps: Int, val audioMillis: Long,
                          val generationMillis: Long, val firstAudioMillis: Long, val realTimeFactor: Double, val peakRssOverBaselineMb: Long, val loadMillis: Long) {
    fun tsv(): String = listOf(config.steps, config.threads, config.pin, "0x" + java.lang.Long.toHexString(config.cpuMask), textId, chars, reps, audioMillis,
        generationMillis, firstAudioMillis, String.format(Locale.ROOT, "%.3f", realTimeFactor), peakRssOverBaselineMb, loadMillis).joinToString("\t")

    companion object {
        const val HEADER = "steps\tthreads\tpin\tcpu_mask\ttext\tchars\treps\taudio_ms\tgen_ms\tfirst_audio_ms\trtf\tpeak_rss_over_baseline_mb\tload_ms"
    }
}

/**
 * Measures the voice engine on the machine it runs on (docs/speech.md, "Measured speed"): for every distinct (threads, cpuMask) it loads an
 * engine of its own, then per steps value runs one warm-up synthesis and [reps] measured ones per text. Results are medians; the peak resident
 * set is sampled every [SAMPLE_MILLIS] ms from [rssKb] and reported over the resident set before the engine was loaded. [wavFor] receives the
 * audio of the first measured run of [wavText] per config, so a person can listen to what each setting sounds like.
 */
class TtsBench(private val files: SupertonicFiles, private val voiceId: Int, private val language: String, private val rssKb: () -> Long,
               private val wavFor: (TtsBenchConfig, ByteArray) -> Unit = { _, _ -> }, private val wavText: String? = null,
               private val log: (String) -> Unit = {}) {
    fun run(configs: List<TtsBenchConfig>, texts: Map<String, String>, reps: Int): List<TtsBenchResult> {
        require(reps >= 3) { "At least three measured runs are needed for a median" }
        require(texts.isNotEmpty() && configs.isNotEmpty()) { "Nothing to measure" }
        val out = ArrayList<TtsBenchResult>()
        val warm = texts.entries.minBy { it.value.length }.value
        for ((key, group) in configs.groupBy { it.threads to it.cpuMask }) {
            val sampler = PeakSampler(rssKb)
            val baseline = rssKb()
            val loadStart = System.nanoTime()
            val engine = SherpaTextToSpeech(SherpaRuntime(), key.first, steps = group.first().steps, cpuMask = key.second)
            engine.load("bench", files)
            val loadMillis = (System.nanoTime() - loadStart) / 1_000_000
            try {
                for (config in group) {
                    engine.steps = config.steps
                    engine.synthesize(warm, voiceId, 1.0f, language) { _, _ -> true }
                    sampler.reset(baseline)
                    for ((id, text) in texts) {
                        val runs = ArrayList<TtsResult>()
                        repeat(reps) { rep ->
                            val pcm = if (rep == 0 && id == wavText) ByteArrayOutputStream() else null
                            runs += engine.synthesize(text, voiceId, 1.0f, language) { samples, _ -> pcm?.let { WavEncoder.pcm16(samples, it) }; true }
                            if (pcm != null) wavFor(config, WavEncoder.wav(runs.last().sampleRate, pcm.toByteArray()))
                        }
                        val row = TtsBenchResult(config, id, text.length, reps, median(runs.map { it.audioMillis }), median(runs.map { it.processingMillis }),
                            median(runs.map { it.firstAudioMillis }), median(runs.map { it.realTimeFactor }), sampler.peakOverBaselineMb(), loadMillis)
                        log(row.tsv()); out += row
                    }
                }
            } finally { sampler.stop(); engine.close() }
        }
        return out
    }

    private fun <T : Comparable<T>> median(values: List<T>): T = values.sorted()[values.size / 2]

    companion object {

        /** Resident set in kB from the lines of /proc/self/status (the platform adapter reads the file); 0 when VmRSS is absent. */
        fun parseVmRssKb(statusLines: Sequence<String>): Long = runCatching {
            statusLines.firstOrNull { it.startsWith("VmRSS:") }?.filter { it.isDigit() }?.toLong()
        }.getOrNull() ?: 0L
    }
}

/** CPU masks from the cpufreq topology: [performance] = every cluster but the lowest-clock one (as for the language model), [all] = every CPU. */
object TtsCpuSets {
    fun mask(cpus: Collection<Int>): Long = cpus.filter { it in 0..62 }.fold(0L) { acc, cpu -> acc or (1L shl cpu) }

    fun performanceMask(topology: nodellm.core.CpuTopology): Long =
        if (topology.heterogeneous) mask(topology.clusters.dropLast(1).flatMap { it.cores }) else 0L

    /** The clusters of the topology as ordered masks, fastest first: used to measure one cluster, the fast ones together, and no restriction. */
    fun options(topology: nodellm.core.CpuTopology): List<Pair<String, Long>> = buildList {
        add("free" to 0L)
        if (topology.heterogeneous) {
            add("perf" to performanceMask(topology))
            if (topology.clusters.size > 2) add("top" to mask(topology.clusters.first().cores))
        }
    }
}

/**
 * Samples [read] every [periodMillis] ms on a daemon thread and keeps the peak above a baseline. [stop] ends the thread quietly: the interrupt that wakes
 * its sleep is its normal end, never an uncaught exception (that once killed the app process).
 */
class PeakSampler(private val read: () -> Long, private val periodMillis: Long = 50L) {
    @Volatile private var peakKb = 0L
    @Volatile private var baselineKb = 0L
    @Volatile private var running = true
    private val thread = Thread({
        try { while (running) { peakKb = maxOf(peakKb, read()); Thread.sleep(periodMillis) } } catch (_: InterruptedException) { }
    }, "nodellm-peak-sampler").apply { isDaemon = true; start() }

    fun reset(baseline: Long) { baselineKb = baseline; peakKb = 0L }
    fun peakOverBaselineMb(): Long = (peakKb - baselineKb).coerceAtLeast(0) / 1024
    /** Stops and waits for the thread; safe to call twice. */
    fun stop() { running = false; thread.interrupt(); thread.join(1000) }
    fun alive(): Boolean = thread.isAlive
}
