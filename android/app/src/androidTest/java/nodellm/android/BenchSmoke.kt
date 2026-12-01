package nodellm.android

import android.content.Context
import android.os.SystemClock
import nodellm.core.BatchPlanning
import nodellm.core.ChatMessage
import nodellm.core.GenerationParameters
import nodellm.core.KvCacheMode
import java.io.File

/**
 * Baseline of native CPU inference: prefill, decode, TTFT, memory, faults and temperatures per configuration.
 * Synthetic prompts, greedy decoding, one warm-up and N timed runs. Test code only; no product preference is changed.
 * A "-S" suffix (for example "t4b4-F16-S") loads the model with streaming weights from storage.
 */
object BenchSmoke {
    const val CONTEXT = 2048
    const val PROMPT_TOKENS = 256
    private const val MODEL = "bench"
    private const val SENTENCE = "The river flows past old stone bridges while farmers carry baskets of apples to the market. "
    private val ids = Regex("t(\\d+)b(\\d+)-(F16|Q8_0)(-S)?")

    data class Config(val threads: Int, val threadsBatch: Int, val cache: KvCacheMode, val streaming: Boolean = false) {
        val id get() = "t${threads}b${threadsBatch}-${cache.name}" + if (streaming) "-S" else ""
    }

    /** Spec items look like "t4b8-F16": decode threads, batch threads, KV cache, optional streaming suffix. */
    fun parse(spec: String): List<Config> = spec.split(',').map { item ->
        val match = ids.matchEntire(item.trim()) ?: error("Bad configuration: $item")
        Config(match.groupValues[1].toInt(), match.groupValues[2].toInt(), KvCacheMode.valueOf(match.groupValues[3]),
            streaming = match.groupValues[4].isNotEmpty())
    }

    fun run(context: Context, file: File, configs: List<Config>, repeats: Int, pauseMs: Long, decodeTokens: Int): Map<String, Any?> {
        val results = configs.mapIndexed { order, config ->
            if (order > 0) Thread.sleep(pauseMs)   // limits thermal drift between configurations
            measure(context, file, config, order, repeats, decodeTokens)
        }
        return mapOf("model" to file.name, "bytes" to file.length(), "hardware" to BenchEnv.hardware(),
            "contextSize" to CONTEXT, "promptTokensTarget" to PROMPT_TOKENS, "decodeTokensTarget" to decodeTokens,
            "repeats" to repeats, "warmupRuns" to 1, "pauseMs" to pauseMs, "configs" to results)
    }

    private fun measure(context: Context, file: File, config: Config, order: Int, repeats: Int, decodeTokens: Int): Map<String, Any?> {
        val backend = NativeBackend()
        try {
            val peakReset = BenchEnv.resetPeak()
            val batteryBefore = BenchEnv.batteryC(context)
            val cpuBefore = BenchEnv.cpuThermalC()
            val loadStart = SystemClock.elapsedRealtimeNanos()
            backend.load(file, MODEL, CONTEXT, config.threads, cache = config.cache, streaming = config.streaming,
                threadsBatch = config.threadsBatch, batch = BatchPlanning.resolve(0, 0, config.streaming))
            val loadMs = (SystemClock.elapsedRealtimeNanos() - loadStart) / 1e6
            val loadSummary = backend.loadSummary
            val memoryAfterLoad = BenchEnv.memory()
            val body = calibrate(backend)
            timed(backend, prompt(body, "warm-up"), decodeTokens)   // warm-up: not recorded
            val runs = (1..repeats).map { run -> measureRun(context, backend, body, run, decodeTokens) }
            return mapOf("id" to config.id, "order" to order, "threads" to config.threads, "streaming" to config.streaming,
                "threadsBatch" to config.threadsBatch, "kvCache" to config.cache.name, "loadMs" to loadMs,
                "loadSummary" to loadSummary, "memoryAfterLoad" to memoryAfterLoad,
                "peakResetOk" to peakReset, "batteryBeforeC" to batteryBefore, "batteryAfterC" to BenchEnv.batteryC(context),
                "cpuThermalBeforeC" to cpuBefore, "cpuThermalAfterC" to BenchEnv.cpuThermalC(),
                "summary" to summary(runs), "runs" to runs)
        } finally { backend.close() }
    }

    private fun measureRun(context: Context, backend: NativeBackend, body: String, run: Int, decodeTokens: Int): Map<String, Any?> {
        val prefill = timed(backend, prompt(body, "prefill-$run"), 1)
        val faultsBefore = BenchEnv.majorFaults()
        val decode = timed(backend, prompt(body, "decode-$run"), decodeTokens)
        val faults = BenchEnv.majorFaults() - faultsBefore
        return mapOf("run" to run, "prefill" to prefill, "decode" to decode,
            "prefillTokensPerSecond" to prefill.promptTokens * 1000.0 / prefill.ttftMs,
            "decodeTokensPerSecond" to (decode.completionTokens - 1) * 1000.0 / (decode.totalMs - decode.ttftMs),
            "endToEndTokensPerSecond" to decode.completionTokens * 1000.0 / decode.totalMs,
            "majorFaultsDuringDecodeCall" to faults, "majorFaultsPerDecodeToken" to faults.toDouble() / maxOf(1, decode.completionTokens),
            "memory" to BenchEnv.memory(), "batteryC" to BenchEnv.batteryC(context), "cpuThermalC" to BenchEnv.cpuThermalC())
    }

    private fun summary(runs: List<Map<String, Any?>>): Map<String, Any> {
        fun values(key: String) = runs.map { it[key] as Double }
        val decodes = runs.map { it["decode"] as Timed }
        return mapOf("prefillTokensPerSecond" to BenchStats.summary(values("prefillTokensPerSecond")),
            "decodeTokensPerSecond" to BenchStats.summary(values("decodeTokensPerSecond")),
            "endToEndTokensPerSecond" to BenchStats.summary(values("endToEndTokensPerSecond")),
            "majorFaultsPerDecodeToken" to BenchStats.summary(values("majorFaultsPerDecodeToken")),
            "prefillTtftMs" to BenchStats.summary(runs.map { (it["prefill"] as Timed).ttftMs }),
            "decodeTtftMs" to BenchStats.summary(decodes.map { it.ttftMs }),
            "promptTokens" to decodes.map { it.promptTokens }.distinct(),
            "completionTokens" to decodes.map { it.completionTokens }.distinct(),
            "peakVmHwmKb" to runs.maxOf { ((it["memory"] as Map<*, *>)["vmHwmKb"] as Long?) ?: 0L }.toDouble())
    }

    data class Timed(val promptTokens: Int, val completionTokens: Int, val ttftMs: Double, val totalMs: Double)

    /** Time to first streamed text (prefill plus the first token) and total time, measured on the calling thread. */
    private fun timed(backend: NativeBackend, text: String, maximumTokens: Int): Timed {
        var first = 0L
        val start = SystemClock.elapsedRealtimeNanos()
        val outcome = backend.generate(MODEL, listOf(ChatMessage("user", text)), parameters(maximumTokens), { false }) {
            if (first == 0L) first = SystemClock.elapsedRealtimeNanos()
        }
        val end = SystemClock.elapsedRealtimeNanos()
        check(first > 0L && outcome.promptTokens != null && outcome.completionTokens != null) { "Generation returned no timing data" }
        return Timed(outcome.promptTokens!!, outcome.completionTokens!!, (first - start) / 1e6, (end - start) / 1e6)
    }

    /** Greedy (temperature 0), fixed top-p; thinking effort low and "/no_think" keep reasoning tokens small and stable. */
    private fun parameters(maximumTokens: Int) = GenerationParameters(maximumTokens, 0.0, 0.9, thinkingEffort = "low")

    /** Repeats a sentence until the chat prompt reaches the target token count. */
    private fun calibrate(backend: NativeBackend): String {
        var body = SENTENCE
        while (backend.promptTokens(MODEL, listOf(ChatMessage("user", prompt(body, "calibration"))), parameters(1)).size < PROMPT_TOKENS) {
            body += SENTENCE
        }
        return body
    }

    /** The nonce changes the start of each prompt, so no request reuses another request's prompt cache. The request for a
     *  long answer keeps decoding going past the end-of-sequence token that earlier short prompts reached after 17 tokens. */
    private fun prompt(body: String, nonce: String) =
        "Benchmark $nonce. $body\nWrite a long, detailed multi-paragraph essay about the text above, at least 400 words. /no_think"
}
