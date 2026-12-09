package nodellm.android

import nodellm.core.ChatMessage
import nodellm.core.GenerationParameters
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

object ContextNumericalSmoke {
    fun check(file: File): Map<String, Any> {
        val backend = NativeBackend()
        try {
            backend.load(file, "numerical", 2048, 2) // the default system prompt alone is about 500 tokens
            val messages = listOf(ChatMessage("user", "A short explanation of blue sky."))
            val fresh = backend.promptLogits(messages)
            var chunks = 0
            backend.generate("numerical", listOf(ChatMessage("user", "Another user's private conversation about cats.")),
                GenerationParameters(16, 0.0, nodeClock = FixedClock.NOW), { chunks >= 3 }) { chunks++ }
            val reused = backend.promptLogits(messages)
            check(fresh.size > 1 && fresh.size == reused.size)
            check(fresh.all { it.isFinite() } && reused.all { it.isFinite() })
            val errors = fresh.indices.map { abs(fresh[it].toDouble() - reused[it]) }
            val maxError = errors.max()
            val referenceNorm = fresh.sumOf { it.toDouble() * it }
            val relativeRms = sqrt(errors.sumOf { it * it } / referenceNorm.coerceAtLeast(1e-30))
            val argmax = fresh.indices.maxBy { fresh[it] }
            check(reused.indices.maxBy { reused[it] } == argmax && maxError <= 1e-5) {
                "Reused context changes prompt logits: max absolute error $maxError"
            }
            return mapOf("shape" to listOf(fresh.size), "dtype" to "float32",
                "freshRange" to listOf(fresh.min(), fresh.max()), "reusedRange" to listOf(reused.min(), reused.max()),
                "maximumAbsoluteError" to maxError, "meanAbsoluteError" to errors.average(),
                "relativeRmsError" to relativeRms, "argmaxUnchanged" to true,
                "comparison" to "Fresh first context vs same prompt after another cancelled request, same weights/runtime; not BF16 vs quantized quality validation.")
        } finally { backend.close() }
    }
}
