package nodellm.gateway

/** Regression (17 October, phone): documents.read with id "1" ended the run with "Invalid UUID string: 1". A value the
 *  tool rejects before running goes back to the model as a failed result; nothing runs; repeated invalid calls stop. */
fun main() {
    val oversized = "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">" + "x".repeat(40_000) + "</param></function>"
    ConversationFixture().use { fixture ->
        fixture.answer = { messages, _ -> if (messages.last().role == "tool") "Fixed answer." else oversized }
        val run = fixture.terminal(fixture.submit(tokens = 256))
        check(run["state"].asString == "COMPLETED" && run["output"].asString == "Fixed answer." && fixture.executions.get() == 0) { run.toString() }
        val feedback = fixture.turns.last().first.last()
        check(feedback.role == "tool" && "No tool was executed" in feedback.content && "Invalid UUID" !in feedback.content) { feedback.content }
    }
    ConversationFixture().use { fixture ->
        var attempt = 0
        fixture.answer = { _, _ -> attempt++; oversized.replace("xxxx", "xxxx$attempt") }
        val run = fixture.terminal(fixture.submit(tokens = 512))
        check(run["state"].asString == "FAILED" && fixture.executions.get() == 0 && attempt <= 6) { "$attempt turns: $run" }
    }
    // An invented tool (the model wrote "bash" on the phone) is explained once with the real tools, never "denied by the master".
    ConversationFixture().use { fixture ->
        fixture.answer = { messages, _ -> if (messages.last().role == "tool") "Done." else "<function name=\"bash\"><param name=\"command\">python3 calc.py</param></function>" }
        val run = fixture.terminal(fixture.submit(tokens = 256)); val feedback = fixture.turns.last().first.last().content
        check(run["state"].asString == "COMPLETED" && fixture.executions.get() == 0 && "bash is not available here" in feedback && "code.run" in feedback) { feedback }
    }
    // Regression (deep research on the phone): a repeated identical result ended the run with no answer. Tools now close
    // after the second labelled repeat (RepeatedResults.CLOSE_AT = 3 occurrences), and the next step answers with what was found.
    ConversationFixture().use { fixture ->
        var call = 0
        fixture.execution = { _, _ -> ToolExecution("404 page not found") }
        fixture.answer = { _, parameters -> if (parameters.tools.isEmpty()) "Python 3.14 is the latest (python.org); 3.15 notes were unavailable."
            else "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(${++call})</param></function>" }
        val run = fixture.terminal(fixture.submit(tokens = 512))
        check(run["state"].asString == "COMPLETED" && "3.14" in run["output"].asString && fixture.executions.get() == RepeatedResults.CLOSE_AT) { run.toString() }
        check("No more tool calls are available" in fixture.turns.last().second.turnNotes && fixture.turns.last().second.tools.isEmpty())
    }
    println("Conversation argument checks passed: rejected values return to the model, nothing executes, repeated invalid calls stop")
}
