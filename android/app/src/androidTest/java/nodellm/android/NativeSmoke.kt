package nodellm.android

import nodellm.core.ChatMessage
import nodellm.core.GenerationParameters
import java.io.File
import android.os.SystemClock

object NativeSmoke {
    fun unicode(): Boolean {
        val expected = "Risposta è 🚀 中文"
        val output = StringBuilder()
        val sink = TokenSink({ false }, { text: String -> output.append(text) })
        expected.toByteArray().forEach { sink.onChunk(byteArrayOf(it)) }
        sink.finish()
        check(output.toString() == expected) { "Split UTF-8 decoding failed" }
        return true
    }

    fun inference(file: File): Map<String, Any> {
        val backend = NativeBackend()
        try {
            val start = SystemClock.elapsedRealtime()
            backend.load(file, "smoke", 2048, 2) // the default system prompt alone is about 500 tokens
            val loadMs = SystemClock.elapsedRealtime() - start
            val outputs = mutableListOf<String>()
            val durations = mutableListOf<Long>()
            val timings = mutableListOf<Map<String, Any>>()
            repeat(2) {
                val output = StringBuilder()
                var firstTextMs: Long? = null
                val generationStart = SystemClock.elapsedRealtime()
                val outcome = backend.generate("smoke", listOf(ChatMessage("user", "Say hello. /no_think")),
                    GenerationParameters(16, 0.0, 0.9), { false }) { text ->
                    if (firstTextMs == null) firstTextMs = SystemClock.elapsedRealtime() - generationStart
                    output.append(text)
                }
                check(outcome.promptTokens!! > 0 && outcome.completionTokens!! in 1..16)
                val totalMs = SystemClock.elapsedRealtime() - generationStart
                durations += totalMs
                // Timing from this smoke only: first streamed text, and decode rate after it (includes reasoning tokens).
                val ttft = firstTextMs ?: totalMs
                val decodeMs = (totalMs - ttft).coerceAtLeast(1L)
                timings += mapOf("promptTokens" to outcome.promptTokens!!, "completionTokens" to outcome.completionTokens!!,
                    "ttftMs" to ttft, "totalMs" to totalMs,
                    "decodeTokensPerSecond" to (outcome.completionTokens!! * 1000.0 / decodeMs).let { Math.round(it * 10) / 10.0 })
                check(output.isNotBlank()) { "Native inference returned no text" }
                outputs += output.toString()
            }
            check(outputs[0] == outputs[1]) { "Greedy generation changed between identical requests" }
            val cancelled = StringBuilder()
            backend.generate("smoke", listOf(ChatMessage("user", "Say hello.")),
                GenerationParameters(16), { true }, cancelled::append)
            check(cancelled.isEmpty()) { "Cancelled request emitted text" }
            return mapOf("backend" to "llama.cpp CPU", "context" to 2048, "threads" to 2,
                "maximumTokens" to 16, "temperature" to 0.0, "loadMs" to loadMs,
                "generationMs" to durations, "timings" to timings, "outputs" to outputs, "cancellation" to true,
                "purpose" to "Smoke test; timings are not a latency or quality benchmark")
        } finally { backend.close() }
    }
}
