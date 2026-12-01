package nodellm.gateway

import nodellm.core.*

private fun question(text: String) = "<function name=\"user.ask\"><param name=\"question\">$text</param><param name=\"choices\">[\"Text\",\"CSV\",\"JSON\"]</param></function>"

fun main() {
    repeat(12) { iteration ->
        ConversationFixture().use { fixture ->
            fixture.policy.configure(fixture.master, Channel.NATIVE, UserQuestion.NAME, Decision.ALLOW)
            fixture.answer = { _, parameters ->
                when (fixture.turns.size) {
                    1 -> question("Which format?") + if (iteration % 3 == 0) question("Another preference?") else ""
                    2 -> {
                        check(parameters.tools.none { it.name == UserQuestion.NAME }) { "Question was offered again after the answer" }
                        check(parameters.tools.any { it.name == "code.run" }) { "Autonomous work tools were removed" }
                        if (iteration % 3 == 1) question("May I start now?") else "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(42)</param></function>"
                    }
                    3 -> if (iteration % 3 == 1) "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(42)</param></function>" else "Completed using your custom format"
                    else -> "Completed using your custom format"
                }
            }
            val id = fixture.conversations.submit(fixture.first,
                GenerationRequest(listOf(ChatMessage("user", "Prepare the result; ask only for the indispensable format")),
                    "fixture", GenerationParameters(512, 0.0, approvalMode = "auto_allowed")),
                listOf(UserQuestion.NAME, "code.run"), retained = false)["id"] as String
            awaitConversationCheck { fixture.result(id)?.get("state")?.asString == "WAITING_USER" }
            val tool = fixture.result(id)!!.get("activeTool").asString
            val waiting = fixture.broker.result(fixture.first, tool)!!
            check(waiting["questionChoices"] == listOf("Text", "CSV", "JSON"))
            check(fixture.broker.answer(fixture.other, tool, "wrong owner") == null)
            fixture.broker.answer(fixture.first, tool, "Custom free-text format")
            val terminal = fixture.terminal(id)
            check(terminal.get("state").asString == "COMPLETED") { terminal }
            check(fixture.executions.get() == 1) { "The task must continue after clarification" }
            val questionCalls = terminal.getAsJsonArray("events").count {
                val event = it.asJsonObject
                event.get("type").asString == "tool_start" && event.getAsJsonObject("data").getAsJsonObject("call").get("name").asString == UserQuestion.NAME
            }
            check(questionCalls == 1) { "More than one live clarification in the same request" }
            check(fixture.turns.flatMap { it.first }.any { it.role == "tool" && it.content.contains("Custom free-text format") })
        }
    }
    println("Clarification flow passed: 12 runs, one 3+1 wait, owner isolation, free-text continuation, no serial/batched questions, work tools retained")
}
