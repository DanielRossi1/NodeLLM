package nodellm.gateway

import nodellm.core.*

/** The argument-correction budget counts consecutive refused attempts: three in a row are corrected, a fourth fails the run,
 *  and a tool that ran and succeeded starts the count again. Regression: two refusals in total ended runs that were making progress. */
fun main() {
    val bash = { index: Int -> "<function name=\"bash\"><param name=\"command\">echo $index</param></function>" }
    val valid = "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(6 * 7)</param></function>"
    // Refused, refused, a run that succeeds (budget reset), then three refusals in a row: still corrected, so the run answers.
    ConversationFixture().use { fixture ->
        val script = listOf(bash(1), bash(2), valid, bash(3), bash(4), bash(5), "Done.")
        var step = 0
        fixture.answer = { _, _ -> script[minOf(step++, script.lastIndex)] }
        val run = fixture.terminal(fixture.submit(tokens = 2048))
        check(run["state"].asString == "COMPLETED" && run["output"].asString == "Done." && fixture.executions.get() == 1) { run.toString() }
    }
    // Four refusals in a row: the fourth is not corrected; nothing runs and the run fails with the explicit message.
    ConversationFixture().use { fixture ->
        val script = listOf(bash(1), bash(2), bash(3), bash(4), "Never reached.")
        var step = 0
        fixture.answer = { _, _ -> script[minOf(step++, script.lastIndex)] }
        val run = fixture.terminal(fixture.submit(tokens = 2048))
        check(run["state"].asString == "FAILED" && fixture.executions.get() == 0 && fixture.turns.size == ConversationRun.MAX_ARGUMENT_CORRECTIONS + 1) {
            "turns=${fixture.turns.size}: $run" }
        check("kept calling tools that are not available" in run["error"].asString) { run["error"].asString }
    }
    check(ConversationRun.MAX_ARGUMENT_CORRECTIONS == 3) { "limit is three consecutive refusals" }
    println("Argument budget checks passed: three consecutive refusals are corrected, a fourth fails, a successful tool resets the count")
}
