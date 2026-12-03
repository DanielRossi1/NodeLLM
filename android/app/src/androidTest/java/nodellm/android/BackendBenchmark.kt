package nodellm.android

import android.os.Debug
import android.os.SystemClock
import nodellm.core.*
import java.io.File

/** Fixed synthetic prompts, real JNI inference; no production preferences or model selection. */
object BackendBenchmark {
    private val prompt = listOf(ChatMessage("user", "Explain why the sky looks blue in two short sentences."))
    private val parameters = GenerationParameters(32, 0.0, 0.9)

    fun run(file: File): Map<String, Any> {
        val configurations = listOf(2, 4).map { threads ->
            val backend = NativeBackend()
            try {
                val loadStart = SystemClock.elapsedRealtimeNanos()
                backend.load(file, "benchmark", 2048, threads) // the default system prompt alone is about 500 tokens
                val loadMs = (SystemClock.elapsedRealtimeNanos() - loadStart) / 1e6
                val samples = mutableListOf<Map<String, Any>>()
                val outputs = mutableListOf<String>()
                repeat(7) { iteration ->
                    val output = StringBuilder()
                    val start = SystemClock.elapsedRealtimeNanos()
                    val cpuStart = Debug.threadCpuTimeNanos()
                    var first = 0L
                    val result = backend.generate("benchmark", prompt, parameters, { false }) { text ->
                        if (first == 0L) first = SystemClock.elapsedRealtimeNanos()
                        output.append(text)
                    }
                    val end = SystemClock.elapsedRealtimeNanos()
                    check(first > 0 && result.completionTokens!! > 0)
                    val text = output.toString()
                    outputs += text
                    if (iteration >= 2) samples += mapOf(
                        "latencyMs" to (end - start) / 1e6, "ttftMs" to (first - start) / 1e6,
                        "outputTokens" to result.completionTokens!!, "promptTokens" to result.promptTokens!!,
                        "tokensPerSecondEndToEnd" to result.completionTokens!! * 1e9 / (end - start),
                        "callingThreadCpuMs" to (Debug.threadCpuTimeNanos() - cpuStart) / 1e6,
                        "nativeHeapBytes" to Debug.getNativeHeapAllocatedSize())
                }
                check(outputs.distinct().size == 1) { "Request state leaked between identical greedy requests" }
                val reference = outputs.last()
                backend.generate("benchmark", listOf(ChatMessage("user", "A different conversation about cats.")),
                    parameters, { true }) { error("Cancelled request emitted text") }
                var pieces = 0
                backend.generate("benchmark", listOf(ChatMessage("user", "Describe a cat in detail.")),
                    parameters, { pieces >= 3 }) { pieces++ }
                check(pieces in 1..3)
                check(runCatching { backend.generate("benchmark", prompt, GenerationParameters(2048), { false }) {} }.isFailure)
                check(runCatching { backend.generate("benchmark", prompt, parameters, { false }) { error("Synthetic callback failure") } }.isFailure)
                val afterCancel = StringBuilder()
                backend.generate("benchmark", prompt, parameters, { false }, afterCancel::append)
                check(afterCancel.toString() == reference) { "Cancellation contaminated the next request" }
                val latencies = samples.map { it["latencyMs"] as Double }.sorted()
                val firstToken = samples.map { it["ttftMs"] as Double }.sorted()
                mapOf("threads" to threads, "loadMs" to loadMs, "warmupIterations" to 2, "samples" to samples,
                    "medianLatencyMs" to latencies[2], "medianTtftMs" to firstToken[2],
                    "output" to reference, "repeatableGreedy" to true, "cancelIsolation" to true, "errorIsolation" to true)
            } finally { backend.close() }
        }
        return mapOf("context" to 2048, "maximumTokens" to 32, "temperature" to 0.0, "topP" to 0.9,
            "prompt" to prompt.single().content, "configurations" to configurations,
            "status" to File("/proc/self/status").readLines().filter { it.startsWith("VmHWM:") || it.startsWith("VmRSS:") },
            "battery" to read("/sys/class/power_supply/battery/temp"),
            "limitations" to "Five samples/configuration; no P90/P99 or sustained-performance claim. Calling-thread CPU excludes native workers; VmHWM is whole-process high water including prior smoke tests.")
    }

    private fun read(path: String): String = runCatching { File(path).readText().trim() }.getOrDefault("unavailable")
}
