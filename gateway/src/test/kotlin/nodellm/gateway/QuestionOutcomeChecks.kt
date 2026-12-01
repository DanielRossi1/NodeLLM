package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.atomic.AtomicLong

/** Actual driver/broker with synthetic model and injectable expiry clock; no real inference or tool execution. */
fun main() { listOf("answered", "cancelled", "expired", "answered-repeat", "cancelled-repeat", "expired-repeat").forEach(::questionOutcomeCheck) }

private fun questionOutcomeCheck(mode: String) {
    val clock = AtomicLong(1000)
    val answered = mode.startsWith("answered")
    val repeatQuestion = mode.endsWith("-repeat")
    QuestionFixture(toolClock = clock::get).use { fixture ->
        fixture.policy.configure(fixture.master, Channel.NATIVE, UserQuestion.NAME, Decision.ALLOW)
        var turn = 0
        fixture.answer = { _, _ ->
            turn++
            if (turn == 1 || repeatQuestion && turn == 2)
                "<function name=\"user.ask\"><param name=\"question\">Which missing value $turn?</param><param name=\"choices\">[\"A\",\"B\",\"C\"]</param></function>"
            else "Final answer with stated assumptions."
        }
        val id = fixture.conversations.submit(fixture.first, GenerationRequest(listOf(ChatMessage("user", "Prepare a report")),
            "fixture", GenerationParameters(512, 0.0)), listOf(UserQuestion.NAME, "code.run"), retained = false)["id"] as String
        awaitQuestionCheck { fixture.result(id)?.get("state")?.asString == "WAITING_USER" }
        val tool = fixture.result(id)!!.get("activeTool").asString
        check(fixture.broker.answer(fixture.other, tool, "foreign") == null)
        if (answered) check(fixture.broker.answer(fixture.first, tool, "Owner's free text outside A/B/C") != null)
        else if (mode.startsWith("expired")) clock.addAndGet(ToolApprovalWindow.DEFAULT_MILLIS+1)
        else check(fixture.broker.cancel(fixture.first, tool))
        val result = fixture.terminal(id)
        check(result.get("state").asString == "COMPLETED") { result }
        check(fixture.turns.size == if (repeatQuestion) 3 else 2)
        for ((_, parameters) in fixture.turns.drop(1)) {
            check(("The user answered your question." in parameters.turnNotes) == answered) { "mode=$mode: wrong answer context" }
            check(("Your question was not answered:" in parameters.turnNotes) == !answered)
            check((parameters.latestUserReply == "Owner's free text outside A/B/C") == answered)
            check(parameters.tools.none { it.name == UserQuestion.NAME })
        }
        if (repeatQuestion) {
            val rejected = fixture.turns.last().first.last { it.role == "tool" }.content
            val answeredHint = "The user answered your question." in rejected || "Continue with the user's answer" in rejected
            check(answeredHint == answered) { "Repeated-question rejection invented an answer: $mode" }
            check(("Your question was not answered:" in rejected) == !answered)
            check(result.getAsJsonArray("events").count { it.asJsonObject.get("type").asString == "tool_start" } == 1)
        }
        check(fixture.executions.get() == 0)
        check(result.get("completionTokens").asInt == fixture.turns.size * 10)
        println("mode=$mode PASS turns=${fixture.turns.size} platformExecutions=0 ownerOnly=true clarificationAdmissions=1")
    }
}
