package nodellm.gateway

import com.google.gson.JsonObject

// Regression: a run record carries contextWindow.shortenedMessages (context degradation); it must be accepted.
fun main() {
    fun window(): JsonObject = JsonObject().apply {
        addProperty("contextSize", 16384); addProperty("promptTokensBefore", 9000); addProperty("promptTokensAfter", 6000)
        addProperty("reservedOutputTokens", 2048); addProperty("removedMessages", 2); addProperty("removedTurns", 1)
    }
    fun message(window: JsonObject): JsonObject = JsonObject().apply {
        addProperty("type", "assistant"); addProperty("text", "Answer"); add("contextWindow", window)
    }
    WorkspaceMessage.validate(message(window()))
    WorkspaceMessage.validate(message(window().apply { addProperty("shortenedMessages", 3) }))
    check(runCatching { WorkspaceMessage.validate(message(window().apply { addProperty("shortenedMessages", -1) })) }.isFailure) { "negative count refused" }
    check(runCatching { WorkspaceMessage.validate(message(window().apply { addProperty("shortened", 1) })) }.isFailure) { "unknown field refused" }
    println("ContextWindowRecordChecks passed: shortenedMessages accepted, negative and unknown fields refused")
}
