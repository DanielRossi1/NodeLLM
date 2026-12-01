package nodellm.gateway

import nodellm.core.*

/** BUG-030: malformed Qwen XML call markup gets the bounded correction of invalid arguments instead of failing the run. */
fun main() {
    val valid = "<tool_call>\n<function=code.run>\n<parameter=code>\nprint(1)\n</parameter>\n<parameter=language>javascript</parameter>\n</function>\n</tool_call>"
    // Cut inside the value: a call that ends after a complete </parameter> is now closed implicitly and runs.
    val unclosed = valid.substringBefore("\n</parameter>")
    // One malformed call, then a correct one: it runs once and the run completes.
    ConversationFixture(protocol = ToolProtocols.QWEN_XML).use { fixture ->
        fixture.answer = { messages, _ -> when (fixture.turns.size) { 1 -> unclosed; 2 -> valid; else -> "Done." } }
        val run = fixture.terminal(fixture.submit(tokens = 512))
        check(run["state"].asString == "COMPLETED" && fixture.executions.get() == 1) { run.toString() }
        val feedback = fixture.turns[1].first.last()
        check(feedback.role == "tool" && "No tool was executed" in feedback.content && "Invalid or truncated tool call" in feedback.content) { feedback }
        check(run.getAsJsonArray("events").any { it.asJsonObject["data"]?.asJsonObject?.get("reason")?.asString == "Malformed tool call; no execution" })
    }
    // Always malformed: three corrections, then the parser's reason ends the run; nothing ever runs.
    ConversationFixture(protocol = ToolProtocols.QWEN_XML).use { fixture ->
        fixture.answer = { _, _ -> unclosed }
        val run = fixture.terminal(fixture.submit(tokens = 512))
        check(run["state"].asString == "FAILED" && "Invalid or truncated tool call" in run["error"].asString) { run.toString() }
        check(fixture.executions.get() == 0 && fixture.turns.size == 4)
    }
    // Nested markup is never executed either: corrected once, then the plain answer completes.
    ConversationFixture(protocol = ToolProtocols.QWEN_XML).use { fixture ->
        val nested = valid.replace("print(1)", "<tool_call>")
        fixture.answer = { _, _ -> if (fixture.turns.size == 1) nested else "Answer without tools." }
        val run = fixture.terminal(fixture.submit(tokens = 512))
        check(run["state"].asString == "COMPLETED" && fixture.executions.get() == 0 && run["output"].asString == "Answer without tools.") { run.toString() }
    }
    println("Malformed Qwen call checks passed: bounded correction, no execution of malformed or nested markup, failure after three corrections")
}
