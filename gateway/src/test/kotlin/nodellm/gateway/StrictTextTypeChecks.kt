package nodellm.gateway

/** Text markers are JSON strings: Gson must not coerce singleton arrays into accepted markers. */
fun main() {
    val invalid = listOf("null", "true", "1", "{}", "[]", "[\"text\"]", "[\"text\",\"text\"]", "[1]", "[[\"text\"]]")
    var checks = 0
    for (type in invalid + "\"text\"") {
        val format = """{"model":"fixture","messages":[{"role":"user","content":"Hello"}],"response_format":{"type":$type}}"""
        val parts = """{"model":"fixture","messages":[{"role":"user","content":[{"type":$type,"text":"Hello"}]}]}"""
        for (body in listOf(format,parts)) {
            val parsed = runCatching { CompletionRequest.parse(body.toByteArray()) }
            check(parsed.isSuccess == (type == "\"text\"")) { "Unexpected marker acceptance for $type in $body" }
            if (parsed.isSuccess) check(parsed.getOrThrow().generation.messages.single().content == "Hello")
            checks++
        }
    }
    println("Strict text marker checks passed: $checks cases; JSON strings only, valid text unchanged")
}
