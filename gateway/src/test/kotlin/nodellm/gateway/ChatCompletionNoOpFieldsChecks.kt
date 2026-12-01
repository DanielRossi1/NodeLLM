package nodellm.gateway

/** BUG-032: default-valued client fields and text-part content are accepted; anything that would change behaviour is not. */
fun main() {
    fun parse(json: String) = runCatching { CompletionRequest.parse(json.toByteArray()) }
    val base = """"model":"test","messages":[{"role":"user","content":"Ciao"}]"""
    val reference = parse("{$base}").getOrThrow().generation
    // Same messages and sampling values as the reference. Explicit penalties also count as supplied fields, which only
    // matters for preset overrides, so the comparison is on messages and parameters.
    fun sameRequest(request: GenerationRequest) = request.messages == reference.messages && request.parameters == reference.parameters
    for (extra in listOf(""""user":"client-42"""", """"presence_penalty":0""", """"frequency_penalty":0.0""", """"logprobs":false""",
            """"response_format":{"type":"text"}""", """"user":"u","presence_penalty":0,"frequency_penalty":0,"n":1"""))
        check(sameRequest(parse("{$base,$extra}").getOrThrow().generation)) { extra }
    // Penalties are real sampling controls now: non-default values reach the generation and out-of-range values are rejected.
    check(parse("{$base,\"presence_penalty\":0.5}").getOrThrow().generation.parameters.presencePenalty == 0.5)
    check(parse("{$base,\"frequency_penalty\":-1}").getOrThrow().generation.parameters.frequencyPenalty == -1.0)
    check(parse("{$base,\"presence_penalty\":2.5}").isFailure && parse("{$base,\"frequency_penalty\":-2.01}").isFailure)
    // response_format json_object is a real output grammar now (see StructuredRouteChecks), not a no-op.
    check(parse("{$base,\"response_format\":{\"type\":\"json_object\"}}").getOrThrow().generation.parameters.structuredGrammar.isNotEmpty())
    for (extra in listOf(""""logprobs":true""", """"response_format":{"type":"grammar"}""",
            """"user":"${"x".repeat(257)}"""", """"tools":[]""", """"logit_bias":{}"""))
        check(parse("{$base,$extra}").isFailure) { extra }
    // Text parts are the same request as a string; images and other parts stay rejected.
    val parts = parse("""{"model":"test","messages":[{"role":"user","content":[{"type":"text","text":"Ciao"}]}]}""").getOrThrow().generation
    check(parts == reference) { parts }
    check(parse("""{"model":"test","messages":[{"role":"user","content":[{"type":"text","text":"A"},{"type":"text","text":"B"}]}]}""").getOrThrow().generation.messages.single().content == "A\nB")
    check(parse("""{"model":"test","messages":[{"role":"user","content":[{"type":"image_url","image_url":{"url":"https://x"}}]}]}""").isFailure)
    check(parse("""{"model":"test","messages":[{"role":"user","content":[]}]}""").isFailure)
    responsesEchoChecks()
    println("Chat Completions no-op field checks passed: default values and text parts accepted unchanged; behaviour-changing values and images rejected")
}

/** Responses API: earlier output items resent as input (stateless multi-turn) keep their echoed id/status. */
fun responsesEchoChecks() {
    fun parse(json: String) = runCatching { ResponsesRequest.parse(json.toByteArray()) }
    val echoed = """{"model":"test","input":[{"role":"user","content":"Ciao"},
        {"type":"message","id":"msg_1","status":"completed","role":"assistant","content":[{"type":"output_text","text":"Salve","annotations":[]}]},
        {"role":"user","content":"E poi?"}]}"""
    val plain = """{"model":"test","input":[{"role":"user","content":"Ciao"},{"role":"assistant","content":[{"type":"output_text","text":"Salve"}]},{"role":"user","content":"E poi?"}]}"""
    check(parse(echoed).getOrThrow().generation == parse(plain).getOrThrow().generation)
    check(parse(echoed.replace("\"completed\"", "\"in_progress\"")).isFailure && parse(echoed.replace("\"msg_1\"", "1")).isFailure)
    println("Responses echo checks passed: id/status of resent output items ignored; unfinished status rejected")
}
