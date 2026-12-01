package nodellm.gateway

import nodellm.core.*

/** a call the master denied is not submitted for approval again in the same run; the model reads the same refusal. */
fun main() {
    val call = "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(6 * 7)</param></function>"
    val fixture = ConversationFixture(Decision.ASK)
    try {
        // A model that repeats the identical call after the refusal, then stops once it has read two tool results.
        fixture.answer = { messages, _ -> if (messages.count { it.role == "tool" } < 2) call else "Understood." }
        var approvals = 0
        val id = fixture.submit(tools = listOf("code.run"))
        awaitConversationCheck {
            fixture.broker.pending(fixture.master, Channel.NATIVE).forEach { approvals++; fixture.broker.approve(fixture.master, Channel.NATIVE, it["id"] as String, false) }
            fixture.result(id)?.get("state")?.asString in ConversationRun.terminalStates
        }
        check(fixture.terminal(id).get("state").asString == "COMPLETED") { "run should complete after the refusal" }
        check(approvals == 1) { "the repeat must not ask the master again, asked $approvals times" }
        check(fixture.executions.get() == 0) { "a denied call must not execute" }
        val results = fixture.turns.last().first.filter { it.role == "tool" }.map { it.content }
        check(results.size == 2) { "both calls must leave a tool result: ${results.size}" }
        check(results.all { "The user denied code.run" in it && "Do not request the same action again in this turn unless the user asks" in it }) { "refusal text: $results" }
    } finally { fixture.close() }
    println("Conversation denial checks passed: a denied call is answered with the same refusal, asked once, never executed")
}
