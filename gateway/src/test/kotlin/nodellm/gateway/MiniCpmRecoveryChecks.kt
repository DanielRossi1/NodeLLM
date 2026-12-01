package nodellm.gateway

import nodellm.core.*

/** raw code markup runs at once; a call cut by the output limit gets one bounded correction, or fails with its cause. */
fun main() {
    val raw = "<function name=\"code.run\"><param name=\"language\">python</param><param name=\"code\">if 1 < 2 and True:\n    print(6 * 7)</param></function>"
    val cut = raw.substring(0, raw.indexOf("</param>"))
    ConversationFixture().use { fixture ->
        fixture.answer = { _, _ -> if (fixture.turns.size == 1) raw else "42" }
        val run = fixture.terminal(fixture.submit(tokens = 512))
        check(run["state"].asString == "COMPLETED" && fixture.executions.get() == 1) { run.toString() }
    }
    // Cut once, then one complete call: the correction says what happened, the second call runs, the run completes.
    ConversationFixture().use { fixture ->
        fixture.answer = { _, _ ->
            fixture.finishReason = if (fixture.turns.size == 1) FinishReason.LENGTH else FinishReason.STOP
            when (fixture.turns.size) { 1 -> cut; 2 -> raw; else -> "42" }
        }
        val run = fixture.terminal(fixture.submit(tokens = 512))
        check(run["state"].asString == "COMPLETED" && fixture.executions.get() == 1) { run.toString() }
        val feedback = fixture.turns[1].first.last()
        check(feedback.role == "tool" && "No tool was executed" in feedback.content && "output limit" in feedback.content) { feedback.content }
    }
    // Cut every time: three corrections, then the run fails with the cause; nothing runs.
    ConversationFixture().use { fixture ->
        fixture.finishReason = FinishReason.LENGTH
        fixture.answer = { _, _ -> cut }
        val run = fixture.terminal(fixture.submit(tokens = 512))
        check(run["state"].asString == "FAILED" && run["error"].asString == ConversationPresentation.LENGTH_MESSAGE) { run.toString() }
        check(fixture.executions.get() == 0 && fixture.turns.size == 4) { fixture.turns.size.toString() }
    }
    // Too little budget left for another call: no retry, the cause is reported at once.
    ConversationFixture().use { fixture ->
        fixture.finishReason = FinishReason.LENGTH
        fixture.answer = { _, _ -> cut }
        val run = fixture.terminal(fixture.submit(tokens = 200))
        check(run["state"].asString == "FAILED" && run["error"].asString == ConversationPresentation.LENGTH_MESSAGE && fixture.turns.size == 1) { run.toString() }
    }
    println("MiniCPM recovery checks passed: raw code runs once, a cut call gets one correction with its cause, bounded retry, no retry without budget")
}
