package nodellm.gateway

import nodellm.core.*

/** Oversized tool output is truncated with a marker on UTF-8 boundaries and never fails the run (audit B3). */
fun main() {
    val small = ToolExecution("short output")
    check(ToolOutputLimit.fit(small) === small) { "small output is returned unchanged" }

    val text = "é€🚀".repeat(20000)
    val fitted = ToolOutputLimit.fit(ToolExecution(text))
    val bytes = fitted.output.toByteArray(Charsets.UTF_8).size
    check(bytes <= ToolOutputLimit.MAX_BYTES) { "limit respected: $bytes" }
    check(fitted.metadata[ToolOutputLimit.TRUNCATED_KEY] == true) { "truncated metadata" }
    val omitted = fitted.metadata[ToolOutputLimit.OMITTED_KEY] as Int
    check(fitted.output.contains("[output truncated: $omitted bytes omitted]") && !fitted.output.contains('�')) { "marker and no broken characters" }
    check(fitted.output.startsWith("é€🚀") && fitted.output.endsWith("é€🚀")) { "head and tail kept on character boundaries" }
    check(text.toByteArray(Charsets.UTF_8).size - omitted == bytes - ToolOutputLimit.marker(omitted).toByteArray(Charsets.UTF_8).size) { "omitted count matches" }

    val failed = ToolOutputLimit.fit(ToolExecution("x".repeat(40 * 1024), failed = true))
    check(failed.failed && failed.output.length <= ToolOutputLimit.MAX_BYTES) { "failed flag kept" }

    // Through the broker: a 40 KiB result must complete, not fail the run.
    val identity = Identity("fixture", "fixture", Role.USER, Scopes.user)
    val executor = object : ToolExecutor {
        override fun definitions() = listOf(ToolDefinition("web.search", "Fixture", true, "Available"))
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution("y".repeat(40 * 1024))
    }
    ToolBroker(ToolPolicy(mapOf("web.search" to Decision.ALLOW)), executor, { true }).use { broker ->
        val started = broker.submit(identity, "web.search", mapOf("query" to "large"))
        val id = started["id"] as String
        var state: Any? = null
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            state = broker.result(identity, id)?.get("state")
            if (state == "COMPLETED" || state == "FAILED") break
            Thread.sleep(20)
        }
        check(state == "COMPLETED") { "large output completes the run: $state" }
        val result = broker.result(identity, id)?.get("result") as ToolExecution
        check(result.output.contains("bytes omitted") && result.metadata[ToolOutputLimit.TRUNCATED_KEY] == true) { "broker keeps the truncated result" }
    }
    println("Tool output limit checks passed: small output unchanged, UTF-8 safe truncation with marker, failed flag kept, 40 KiB run completes")
}
