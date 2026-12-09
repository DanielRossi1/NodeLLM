package nodellm.gateway

import nodellm.core.*

/** BUG-028: two different pages failing alike ("HTTP 403") no longer close every tool of a deep research run. */
fun main() {
    check(WebText.failure("https://a.example/x", "Page unavailable (HTTP 403)") == "a.example: Page unavailable (HTTP 403)")
    check(WebText.failure("https://b.example/y", "Page unavailable (HTTP 403)") != WebText.failure("https://a.example/z", "Page unavailable (HTTP 403)"))
    check(WebText.failure("not a url", "boom") == "boom" && WebText.failure("https://a.example", null) == "a.example: Could not read the public HTTPS page.")
    check(WebText.failure("https://a.example", "x".repeat(900)).length == "a.example: ".length + 500)

    // Driver: the same three calls with the messages of today (no site) and with the site named.
    for (named in listOf(false, true)) ConversationFixture().use { fixture ->
        var call = 0; val urls = listOf("https://a.example/1", "https://b.example/2", "https://c.example/3")
        fixture.execution = { arguments, _ -> val url = urls[arguments.getValue("code").trim().toInt() - 1]
            if (url.startsWith("https://c.")) ToolExecution("Found it")
            else ToolExecution(if (named) WebText.failure(url, "Page unavailable (HTTP 403)") else "Page unavailable (HTTP 403)", failed = true) }
        fixture.answer = { _, parameters -> if (parameters.tools.isEmpty() || call == 3) "Answer." else "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">${++call}</param></function>" }
        val run = fixture.terminal(fixture.submit(tokens = 512))
        val closed = run.getAsJsonArray("events").any { it.asJsonObject["type"].asString == "tools_closed" }
        // Two different blocked sites with the same words are one identical result: the second page is labelled as a repeat, which is
        // false for different sites. Naming the site keeps the texts different, so no false label appears. The third page is new in
        // both cases, so the tools stay open and all three pages run.
        val labelled = run.getAsJsonArray("transcript").any { it.asJsonObject["content"].asString.contains("returned exactly this 2 times") }
        check(run["state"].asString == "COMPLETED" && !closed && fixture.executions.get() == 3 && labelled == !named) { "named=$named labelled=$labelled $run" }
    }
    println("Fetch failure checks passed: failures name their site, different sites never count as an identical result")
}
