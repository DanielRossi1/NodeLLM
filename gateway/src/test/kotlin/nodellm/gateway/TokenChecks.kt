package nodellm.gateway

/** Contract of /v1/tokenize, /v1/detokenize and the count endpoints, with a fake tokenizer. */
fun main() {
    TokenFixture().use { fixture ->
        val ok = fixture.post("/v1/tokenize", """{"content":"ciao"}""")
        check(ok.status == 200 && fixture.json(ok).get("count").asInt == 5) { "content is tokenized with the special prefix by default" }
        check(fixture.json(ok).getAsJsonArray("tokens").map { it.asInt } == listOf(1, 99, 105, 97, 111)) { "fake tokenizer output" }
        check(fixture.json(fixture.post("/v1/tokenize", """{"content":"ciao","add_special":false}""")).get("count").asInt == 4) { "add_special false drops the prefix" }
        check(fixture.post("/v1/tokenize", """{"content":"x","messages":[]}""").status == 400) { "content and messages are exclusive" }
        check(fixture.post("/v1/tokenize", """{"content":"x","extra":1}""").status == 400) { "unknown fields are rejected" }
        check(fixture.post("/v1/tokenize", """{"content":"x","model":"missing"}""").status == 400) { "unknown model is rejected" }
        check(fixture.post("/v1/tokenize", """{"messages":[{"role":"user","content":"abc"}],"add_special":true}""").status == 400) { "add_special with messages is rejected" }
        check(fixture.post("/v1/tokenize", """{"messages":[{"role":"user","content":"abcd"}]}""").let { it.status == 200 && fixture.json(it).get("count").asInt == 4 }) { "messages use the prompt tokenizer" }
        check(fixture.post("/v1/tokenize", """{"content":"BIG"}""").status == 413) { "more than 32768 result tokens is refused" }
        check(fixture.post("/v1/tokenize", """{"content":"${"a".repeat(TokenLimits.CONTENT_BYTES + 1)}"}""").status == 413) { "content above 256 KiB is refused" }
        check(fixture.post("/v1/tokenize", """{"content":"${"a".repeat(TokenLimits.BODY_BYTES)}"}""").status == 413) { "body above 1 MiB is refused" }
        check(fixture.post("/v1/tokenize", """{"content":1}""").status == 400) { "content must be a string" }
        check(fixture.post("/v1/tokenize", """{"content":"x"}""", contentType = "text/plain").status == 415) { "JSON content type is required" }
        check(fixture.send("POST", "/v1/tokenize", """{"content":"x"}""", auth = fixture.noScopeSecret).status == 403) { "inference scope is required" }
        check(fixture.send("GET", "/v1/tokenize", "").status == 405) { "token endpoints accept POST only" }
        check(fixture.json(fixture.post("/v1/detokenize", """{"tokens":[5,1,6]}""")).get("content").asString == "\u0005\u0006") { "control tokens render as nothing" }
        check(fixture.post("/v1/detokenize", """{"tokens":[-1]}""").status == 400) { "negative ids are refused" }
        check(fixture.post("/v1/detokenize", """{"tokens":[1.5]}""").status == 400) { "non-integer ids are refused" }
        // Regression: a fraction must be named as a whole-number error, not reported as a generic id rule.
        for (fraction in listOf("1.5", "7.9")) {
            val reply = fixture.post("/v1/detokenize", """{"tokens":[$fraction]}""")
            check(reply.status == 400 && reply.body.contains("tokens\\\" must be a whole number.")) { "fraction $fraction named: ${reply.status} ${reply.body}" }
        }
        check(fixture.post("/v1/detokenize", """{"tokens":[999999]}""").status == 400) { "ids outside the vocabulary are refused" }
        check(fixture.post("/v1/detokenize", """{"tokens":"5"}""").status == 400) { "tokens must be an array" }
        check(fixture.post("/api/tokens/count", """{"messages":[{"role":"user","content":"abc"}]}""").let { it.status == 200 && fixture.json(it).get("count").asInt == 3 }) { "generic count" }
        check(fixture.post("/v1/messages/count_tokens", """{"model":"fixture","messages":[{"role":"user","content":"abcde"}]}""")
            .let { it.status == 200 && fixture.json(it).get("input_tokens").asInt == 5 }) { "Messages count without max_tokens" }
        check(fixture.post("/v1/messages/count_tokens", """{"model":"fixture","messages":[{"role":"user","content":"x"}],"tools":[]}""").status == 400) { "count keeps the text-only subset" }
        check(fixture.post("/api/tokens/count", """{"messages":[{"role":"user","content":"x"}],"model":"absent"}""").status == 400) { "count checks the model" }
    }
    TokenFixture(models = emptyList()).use { check(it.post("/v1/tokenize", """{"content":"x"}""").status == 503) { "no loaded model" } }
    TokenFixture(tokenizer = false).use { check(it.post("/v1/tokenize", """{"content":"x"}""").status == 501) { "runtime without tokenizer" } }
    println("token endpoint checks passed")
}
