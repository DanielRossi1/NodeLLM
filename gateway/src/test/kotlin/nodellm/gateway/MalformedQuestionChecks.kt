package nodellm.gateway

import com.google.gson.Gson
import nodellm.core.*

private fun question(choices: String, number: Int = 0) =
    "<function name=\"user.ask\"><param name=\"question\">Format $number?</param><param name=\"choices\">$choices</param></function>"

private fun submit(fixture: ConversationFixture): String = fixture.conversations.submit(fixture.first,
    GenerationRequest(listOf(ChatMessage("user", "Prepare a report")), "fixture",
        GenerationParameters(256, 0.0, approvalMode = "auto_allowed")), listOf(UserQuestion.NAME), retained = false)["id"] as String

private fun recover() {
    ConversationFixture().use { fixture ->
        fixture.policy.configure(fixture.master, Channel.NATIVE, UserQuestion.NAME, Decision.ALLOW)
        fixture.answer = { messages, _ -> when (fixture.turns.size) {
            1 -> question("Text, Table, JSON")
            2 -> question("[\"Text\",\"Table\",\"JSON\"]")
            else -> {
                check(UserQuestion.INPUT_CONTEXT in messages.last().content)
                check("Custom format" in messages.last().content)
                "Accepted free text"
            }
        } }
        val id = submit(fixture)
        awaitConversationCheck { fixture.result(id)?.get("state")?.asString in ConversationRun.terminalStates + "WAITING_USER" }
        val waiting = fixture.result(id)!!
        println(Gson().toJson(mapOf("case" to "recover", "state" to waiting["state"].asString,
            "steps" to waiting["steps"].asInt, "platformExecutions" to fixture.executions.get())))
        check(waiting["state"].asString == "WAITING_USER") { "Malformed choices skipped argument correction: $waiting" }
        val toolId = waiting["activeTool"].asString
        check(fixture.broker.answer(fixture.other, toolId, "Foreign answer") == null)
        check(fixture.broker.answer(fixture.first, toolId, "Custom format") != null)
        val completed = fixture.terminal(id)
        val events = completed["events"].asJsonArray.map { it.asJsonObject["type"].asString }
        check(completed["state"].asString == "COMPLETED" && completed["output"].asString == "Accepted free text")
        check(events.count { it == "tool_rejected" } == 1 && events.count { it == "tool_start" } == 1)
        check(fixture.turns.size == 3 && completed["calls"].asInt == 1 && fixture.executions.get() == 0)
        check(completed["completionTokens"].asInt == 30)
    }
}

private fun limit() {
    ConversationFixture().use { fixture ->
        fixture.policy.configure(fixture.master, Channel.NATIVE, UserQuestion.NAME, Decision.ALLOW)
        val invalid = listOf("[", "{", "[1,")
        fixture.answer = { _, _ -> question(invalid[(fixture.turns.size - 1).coerceAtMost(2)], fixture.turns.size) }
        val terminal = fixture.terminal(submit(fixture))
        val events = terminal["events"].asJsonArray.map { it.asJsonObject["type"].asString }
        println(Gson().toJson(mapOf("case" to "limit", "state" to terminal["state"].asString,
            "steps" to terminal["steps"].asInt, "rejections" to events.count { it == "tool_rejected" })))
        check(terminal["state"].asString == "FAILED" && fixture.turns.size == ConversationRun.MAX_ARGUMENT_CORRECTIONS + 1) { "turns=${fixture.turns.size}" }
        check(events.count { it == "tool_rejected" } == ConversationRun.MAX_ARGUMENT_CORRECTIONS && "tool_start" !in events)
        check(terminal["calls"].asInt == 0 && fixture.executions.get() == 0 && !fixture.broker.busy())
        check("kept sending invalid tool arguments" in terminal["error"].asString)
    }
}

fun main(args: Array<String>) {
    when (args.singleOrNull()) { "recover" -> recover(); "limit" -> limit(); else -> { recover(); limit() } }
    println("Malformed question checks passed: one correction, 3+1 owner reply, free text and bounded invalid retries")
}
