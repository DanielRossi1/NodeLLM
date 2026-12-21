package nodellm.gateway

import nodellm.core.*

/**
 * HTTP request bodies are strict JSON. Model-produced JSON in tool arguments stays lenient, but both are depth-bounded on
 * their own token stream, so neither can reach the recursive parser beyond the limit.
 */
fun main() {
    httpBodiesAreStrict()
    modelJsonStaysLenient()
    depthBoundsHoldOnBothPaths()
    println("Strict JSON checks passed: HTTP strict, model JSON lenient, depth bounded on both token streams")
}

private fun httpBodiesAreStrict() {
    val lenient = listOf("{a:1}", "{'a':1}", "{\"a\":1} {\"b\":2}", "{\"a\":1,}", "[1,]", "{\"a\":NaN}", "", "{\"a\":1", "[1] x")
    for (source in lenient) check(runCatching { StrictJson.parse(source) }.isFailure) { "accepted: $source" }
    check(runCatching { JsonInput.objectFrom("{a:1}".toByteArray()) }.isFailure)
    check(runCatching { JsonInput.objectFrom("{choices:['a','b']}".toByteArray()) }.isFailure) { "HTTP must not accept lenient syntax" }
    val nested = "[".repeat(JsonDepth.MAXIMUM) + "]".repeat(JsonDepth.MAXIMUM)
    check(StrictJson.parse(nested).isJsonArray)
    check(runCatching { StrictJson.parse("[".repeat(JsonDepth.MAXIMUM + 1) + "]".repeat(JsonDepth.MAXIMUM + 1)) }.exceptionOrNull() is JsonTooDeep)
    val parsed = JsonInput.objectFrom("{\"text\":\"[[[{\\\"\",\"n\":-1.5e3,\"ok\":true,\"x\":null}".toByteArray())
    check(parsed.get("text").asString == "[[[{\"" && parsed.get("n").asDouble == -1500.0)
}

private fun modelJsonStaysLenient() {
    val choices = ModelJson.parse("{choices:['a','b']}").asJsonObject.getAsJsonArray("choices")
    check(choices.map { it.asString } == listOf("a", "b")) { "Model lenient syntax must parse" }
    check(ModelJson.parse("['Red', Green, 'Blue']").asJsonArray.size() == 3)
    check(UserQuestion.choices(mapOf("question" to "Which?", "choices" to "[Red, Green, Blue]")) == listOf("Red", "Green", "Blue"))
    check(UserQuestion.choices(mapOf("question" to "Which?", "choices" to "['Text','Table','JSON']")) == listOf("Text", "Table", "JSON"))
}

/** A 50k-deep lenient body from the model is rejected by the depth walk before Gson recurses (no StackOverflowError). */
private fun depthBoundsHoldOnBothPaths() {
    val lenientDeep = "{'\"':" + "[".repeat(50_000)
    val deep = "[".repeat(50_000) + "]".repeat(50_000)
    val vault = object : SecretVault {
        override fun read(slot: String): String? = error("No secrets used")
        override fun save(slot: String, secret: String) = error("No secrets used")
    }
    val call = McpCallTool(McpServers(null, vault, client = { _, _, _ -> error("No connection allowed") }))
    onSmallStack {
        for (text in listOf(lenientDeep, deep)) {
            val failure = runCatching { ModelJson.parse(text) }.exceptionOrNull()
            check(failure is JsonTooDeep) { "model JSON not depth-bounded: $failure" }
            check(runCatching { UserQuestion.validate(mapOf("question" to "Which?", "choices" to text)) }.exceptionOrNull() is IllegalArgumentException)
            check(runCatching { call.validate(mapOf("server" to "s", "tool" to "t", "arguments" to text)) }.exceptionOrNull() is IllegalArgumentException)
        }
        check(runCatching { JsonInput.objectFrom(lenientDeep.toByteArray()) }.exceptionOrNull() is IllegalArgumentException)
        check(runCatching { JsonDepth.enforce(deep.toByteArray()) }.exceptionOrNull() is JsonTooDeep)
    }
}

/** Runs [block] on a 256 KiB stack: a recursive parser would overflow here; the depth walk rejects first. */
private fun onSmallStack(block: () -> Unit) {
    var failure: Throwable? = null
    val thread = Thread(null, { failure = runCatching(block).exceptionOrNull() }, "strict-json-small-stack", 256L * 1024)
    thread.start(); thread.join()
    failure?.let { throw it }
}
