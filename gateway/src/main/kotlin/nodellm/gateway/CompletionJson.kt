package nodellm.gateway

import nodellm.core.GenerationOutcome
import nodellm.core.FinishReason

object CompletionJson {
    fun result(id: String, created: Long, model: String, text: String, outcome: GenerationOutcome?): Map<String, Any> {
        val response = base(id, created, model, "chat.completion")
        response["choices"] = listOf(mapOf("index" to 0, "message" to mapOf("role" to "assistant", "content" to text),
            "finish_reason" to reason(outcome)))
        usage(outcome)?.let { response["usage"] = it }
        return response
    }
    fun chunk(id: String, created: Long, model: String, delta: Map<String, String>,
              outcome: GenerationOutcome? = null, final: Boolean = false): Map<String, Any> {
        val response = base(id, created, model, "chat.completion.chunk")
        response["choices"] = listOf(mapOf("index" to 0, "delta" to delta,
            "finish_reason" to if (final) reason(outcome) else null))
        return response
    }
    /** Final chunk requested with stream_options.include_usage: no choices, only the runtime counters. */
    fun usageChunk(id: String, created: Long, model: String, outcome: GenerationOutcome?): Map<String, Any?> =
        base(id, created, model, "chat.completion.chunk") + mapOf("choices" to emptyList<Any>(), "usage" to usage(outcome))
    private fun base(id: String, created: Long, model: String, type: String) =
        mutableMapOf<String, Any>("id" to "chatcmpl-$id", "created" to created, "model" to model, "object" to type)
    private fun reason(outcome: GenerationOutcome?) = when (outcome?.reason) {
        FinishReason.STOP -> "stop"; FinishReason.LENGTH -> "length"
        FinishReason.REPETITION -> "length" // incomplete output: stopped while repeating itself
        FinishReason.LOW_MEMORY -> "length" // incomplete output: the node stopped before the cache outgrew free memory
        else -> error("Completion did not terminate successfully")
    }
    private fun usage(outcome: GenerationOutcome?): Map<String, Int>? {
        val prompt = outcome?.promptTokens ?: return null
        val completion = outcome.completionTokens ?: return null
        return mapOf("prompt_tokens" to prompt, "completion_tokens" to completion, "total_tokens" to prompt + completion)
    }
}
