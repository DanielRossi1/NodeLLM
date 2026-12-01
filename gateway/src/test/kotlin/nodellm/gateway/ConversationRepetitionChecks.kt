package nodellm.gateway

import nodellm.core.*

private const val CODE_CALL = "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(6 * 7)</param></function>"
private const val LOOP = "<function name=\"broken\">\n"

/** a turn stopped for repetition keeps the text before the loop; a second repetition in a row fails the run. */
private fun repeatedCallKeepsEarlierCall() {
    ConversationFixture().use { fixture ->
        fixture.answer = { messages, _ ->
            if (messages.any { it.role == "tool" }) { fixture.finishReason = FinishReason.STOP; "The product is 42." }
            else { fixture.finishReason = FinishReason.REPETITION; CODE_CALL + "\n" + LOOP.repeat(5) }
        }
        val terminal = fixture.terminal(fixture.submit())
        check(terminal["state"].asString == "COMPLETED") { "a repetition after a valid call must not fail the run: $terminal" }
        check(fixture.executions.get() == 1) { "the call before the loop runs once: ${fixture.executions.get()}" }
        check(terminal["output"].asString.contains("The product is 42.")) { "${terminal["output"]}" }
    }
}

private fun repeatedMarkupKeepsVisibleText() {
    ConversationFixture().use { fixture ->
        fixture.answer = { _, _ -> fixture.finishReason = FinishReason.REPETITION; "The result is 42.\n" + LOOP.repeat(5) }
        val terminal = fixture.terminal(fixture.submit(tools = emptyList()))
        check(terminal["state"].asString == "COMPLETED") { "$terminal" }
        check(terminal["output"].asString == "The result is 42.") { "the loop is dropped, the text kept: ${terminal["output"]}" }
    }
}

private fun blankRepetitionGivesHonestAnswer() {
    ConversationFixture().use { fixture ->
        fixture.answer = { _, _ -> fixture.finishReason = FinishReason.REPETITION; LOOP.repeat(5) }
        val terminal = fixture.terminal(fixture.submit(tools = emptyList()))
        check(terminal["state"].asString == "COMPLETED") { "$terminal" }
        check(terminal["output"].asString.startsWith(ConversationRepetition.STOPPED_ANSWER)) { "${terminal["output"]}" }
    }
}

private fun secondRepetitionInARowFails() {
    ConversationFixture().use { fixture ->
        fixture.answer = { messages, _ ->
            fixture.finishReason = FinishReason.REPETITION
            if (messages.any { it.role == "tool" }) "Still looping" + LOOP.repeat(5) else CODE_CALL + "\n" + LOOP.repeat(5)
        }
        val terminal = fixture.terminal(fixture.submit())
        check(terminal["state"].asString == "FAILED" && terminal["error"].asString == ConversationRepetition.FAILED_TWICE) { "$terminal" }
    }
}

/** The loop cut keeps only what precedes the first repeated call; identical calls with no loop are untouched. */
private fun keepCutsOnlyTheLoop() {
    check(ConversationRepetition.keep("plain text") == "plain text") { "text without calls is kept whole" }
    check(ConversationRepetition.keep("A\n$LOOP$LOOP$LOOP") == "A\n") { "the loop is removed" }
    check(ConversationRepetition.keep("$LOOP<function name=\"other\">") == "$LOOP<function name=\"other\">") { "distinct calls are kept" }
}

fun main() {
    val failures = listOf("kept call" to ::repeatedCallKeepsEarlierCall, "visible text" to ::repeatedMarkupKeepsVisibleText,
        "blank" to ::blankRepetitionGivesHonestAnswer, "twice" to ::secondRepetitionInARowFails, "keep" to ::keepCutsOnlyTheLoop)
        .mapNotNull { (name, test) -> runCatching(test).exceptionOrNull()?.let { "$name: ${it.message}" } }
    check(failures.isEmpty()) { failures.joinToString("\n") }
    println("ConversationRepetitionChecks passed")
}
