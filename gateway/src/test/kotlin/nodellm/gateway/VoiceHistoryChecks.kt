package nodellm.gateway

import nodellm.core.*

/**
 * Regression for the hands-free "Conversation failed." on every turn:
 * - an unexpected error names its type instead of a bare generic text, and reaches the diagnostics sink;
 * - a run that failed (or was cancelled without a partial answer) cannot be continued: 409 CONTINUATION_EXPIRED, never a 400 the client cannot map;
 * - a run still going stays a 400 "wait".
 */
fun main() {
    val lines = ArrayList<String>()
    val saved = ToolCallDiagnostics.sink
    ToolCallDiagnostics.sink = { lines += it }
    try {
        val message = IllegalArgumentException("/private/path/secret").unexpectedMessage()
        check(message == "Conversation failed (internal error: IllegalArgumentException)." && "secret" !in message) { message }
        check(lines.single().startsWith("Conversation failed unexpectedly: IllegalArgumentException at ") && "secret" !in lines.single()) { lines.toString() }
    } finally { ToolCallDiagnostics.sink = saved }

    ConversationFixture().use { fixture ->
        fixture.finishReason = FinishReason.LENGTH
        fixture.answer = { _, _ -> "" }
        val failed = fixture.submit(tools = emptyList())
        val state = fixture.terminal(failed).get("state").asString
        check(state == "FAILED") { "the empty answer fails the run: $state" }
        val refused = runCatching { fixture.conversations.previous(fixture.first, failed) }.exceptionOrNull()
        check(refused is ConversationExpired) { "a failed run is not continuable but expired (409): $refused" }
        val request = """{"previousRun":"$failed","messages":[{"role":"user","content":"Again?"}],"tools":[],"parameters":{"maximumTokens":32}}"""
        val reply = fixture.gateway.dispatch("POST", "/api/conversations/runs", "Bearer ${fixture.key.secret}", "application/json", request.toByteArray())
        check(reply.status == 409 && "CONTINUATION_EXPIRED" in reply.body) { "${reply.status} ${reply.body}" }
    }

    // The voice route retries once without the unusable continuation, and only for that refusal.
    val sent = ArrayList<String>()
    val body = { text: String -> com.google.gson.JsonParser.parseString(text).asJsonObject }
    val expired = VoiceRoutes.startAnswer(body("""{"previousRun":"a","messages":[]}""")) { bytes ->
        sent += bytes.toString(Charsets.UTF_8); if ("previousRun" in sent.last()) Reply.error(409, "CONTINUATION_EXPIRED", "gone") else Reply.json(202, mapOf("id" to "r")) }
    check(expired.status == 202 && sent.size == 2 && "previousRun" !in sent[1]) { "retry without the history: $sent" }
    sent.clear()
    val bad = VoiceRoutes.startAnswer(body("""{"previousRun":"a","messages":[]}""")) { bytes -> sent += bytes.toString(Charsets.UTF_8); Reply.error(400, "INVALID_CONVERSATION", "x") }
    check(bad.status == 400 && sent.size == 1) { "other refusals are not retried: $sent" }
}
