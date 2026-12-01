package nodellm.gateway

import nodellm.core.*

/** A broken call next to a valid one: the valid call runs once, the broken one is refused with its own reason in the transcript. */
fun main() {
    val valid = "<tool_call>\n<function=code.run>\n<parameter=code>\nprint(1)\n</parameter>\n<parameter=language>javascript</parameter>\n</function>\n</tool_call>"
    val broken = "<tool_call>\n<function=code.run>\n<parameter=code>\nprint(2)\n</parameter>\n<parameter=code>\nprint(3)\n</parameter>\n</function>\n</tool_call>"
    ConversationFixture(protocol = ToolProtocols.QWEN_XML).use { fixture ->
        fixture.answer = { _, _ -> if (fixture.turns.size == 1) "$broken\n$valid" else "Done." }
        val run = fixture.terminal(fixture.submit(tokens = 512))
        check(run["state"].asString == "COMPLETED" && fixture.executions.get() == 1) { run.toString() }
        val refusal = "Refused tool call(s), not executed: Duplicate parameter"
        check(fixture.turns[1].first.any { it.role == "tool" && refusal in it.content }) { fixture.turns[1].first.toString() }
    }
    println("Qwen partial refusal checks passed: valid sibling runs once, refused call reported with its own reason")
}
