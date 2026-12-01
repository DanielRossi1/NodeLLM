package nodellm.gateway

/** the first of two calls lacked `</tool_call>` before the second `<tool_call>` began. */
fun main() {
    phoneExcerptRunsBothCalls()
    unclosedFirstOfTwoRuns()
    unclosedLastRuns()
    truncatedFinalValueIsRefused()
    middleBrokenRefusedAloneSiblingsRun()
    cutInsideValueRefusesTheTurn()
    textBetweenCallsIsVisibleProse()
    println("Qwen implicit-close checks passed: phone excerpt, unclosed first/last, truncated values, individual refusals")
}

/** The phone log elided the middle of the content value; the reconstructed middle is marked and keeps both calls complete. */
private val phoneExcerpt = listOf(
    "File saved successfully. Now I need to create a test file and run the code to verify the function works.", "</think>", "",
    "<tool_call>", "<function=project.write_file>", "<parameter=path>", "test_somma.py", "</parameter>", "<parameter=content>",
    "def test_somma():", "    \"\"\"Test che verifica la funzione somma\"\"\"", "    from utils import somma", "    ",
    "    # Test case 1: lista vuota", "    assert somma([]) == 0, \"Lista vuota deve restituire 0\"", // elided in the log from here
    "    assert somma([5]) == 5, \"Lista di un elemento\"", "    print(\"Tutti i test passati!\")", "",
    "if __name__ == \"__main__\":", "    test_somma()", "", "</parameter>", "</function>",
    "<tool_call>", "<function=code.run>", "<parameter=path>", "test_somma.py", "</parameter>", "</function>", "</tool_call>",
).joinToString("\n")

private fun phoneExcerptRunsBothCalls() {
    val turn = QwenXmlToolParser.parse(phoneExcerpt, prefilled = true)
    check(turn.reasoning == "File saved successfully. Now I need to create a test file and run the code to verify the function works.") { "reasoning" }
    check(turn.calls.map { it.name } == listOf("project.write_file", "code.run")) { turn.calls.toString() }
    check(turn.calls[0].arguments.getValue("path") == "test_somma.py" && turn.calls[0].arguments.getValue("content").startsWith("def test_somma():")) { "first call" }
    check(turn.calls[1].arguments == mapOf("path" to "test_somma.py") && turn.refusals.isEmpty()) { "second call" }
}

private fun unclosedFirstOfTwoRuns() {
    val first = "<tool_call>\n<function=a.b>\n<parameter=q>\n1\n</parameter>\n</function>\n"
    val turn = QwenXmlToolParser.parse(first + "<tool_call>\n<function=c.d>\n<parameter=r>\n2\n</parameter>\n</function>\n</tool_call>")
    check(turn.calls.map { it.name } == listOf("a.b", "c.d") && turn.refusals.isEmpty()) { turn.toString() }
    val bare = "<tool_call><function=a.b><parameter=q>1</parameter><tool_call><function=c.d><parameter=r>2</parameter></function></tool_call>"
    check(QwenXmlToolParser.parse(bare).calls.size == 2) { "first call without any closing tag" }
}

private fun unclosedLastRuns() {
    val withFunction = "<tool_call><function=a.b><parameter=q>1</parameter></function>"
    check(QwenXmlToolParser.parse("Ok.\n$withFunction").calls.single().arguments == mapOf("q" to "1")) { "ends with </function>" }
    val withParameter = "<tool_call><function=a.b><parameter=q>1</parameter>"
    check(QwenXmlToolParser.parse(withParameter).calls.single().name == "a.b") { "ends with </parameter>" }
}

private fun truncatedFinalValueIsRefused() {
    for (truncated in listOf(
        "<tool_call><function=a.b><parameter=q>1</parameter>\n<parameter=r>partial",
        "<tool_call><function=a.b><parameter=q>1</parameter></fun",
        "<tool_call><function=a.b><parameter=q>1</paramet",
    )) {
        val error = runCatching { QwenXmlToolParser.parse(truncated) }.exceptionOrNull()
        check(error is ToolProtocolError) { "truncated value was not refused: $truncated" }
    }
}

private fun middleBrokenRefusedAloneSiblingsRun() {
    val valid1 = "<tool_call><function=a.b><parameter=q>1</parameter></function></tool_call>"
    val valid3 = "<tool_call><function=e.f><parameter=s>3</parameter></function></tool_call>"
    val badName = "<tool_call><function=Web Search><parameter=q>2</parameter></function></tool_call>"
    val turn = QwenXmlToolParser.parse("$valid1\n$badName\n$valid3")
    check(turn.calls.map { it.name } == listOf("a.b", "e.f")) { turn.toString() }
    check(turn.refusals == listOf("Invalid or truncated tool call")) { turn.refusals.toString() }
    val duplicate = "<tool_call><function=g.h><parameter=q>1</parameter><parameter=q>2</parameter></function></tool_call>"
    val second = QwenXmlToolParser.parse("$valid1\n$duplicate")
    check(second.calls.map { it.name } == listOf("a.b") && second.refusals == listOf("Duplicate parameter")) { second.toString() }
    val five = (1..5).joinToString("\n") { valid1 }
    check((runCatching { QwenXmlToolParser.parse(five) }.exceptionOrNull() as? ToolProtocolError)?.message == "Too many calls in one turn") { "five valid calls" }
}

/** A call cut inside a value may hide a nested call, so the turn is refused even when its siblings are valid. */
private fun cutInsideValueRefusesTheTurn() {
    val valid = "<tool_call><function=a.b><parameter=q>1</parameter></function></tool_call>"
    val nested = "<tool_call><function=c.d><parameter=r>x <tool_call><function=evil.run><parameter=p>1</parameter></function></tool_call>"
    val error = runCatching { QwenXmlToolParser.parse("$valid\n$nested\n$valid") }.exceptionOrNull()
    check(error is ToolProtocolError) { "nested call inside a value must refuse the turn: $error" }
}

/** Prose between two closed calls is visible text, and both calls run (BUG-042, prose after a closed call). */
private fun textBetweenCallsIsVisibleProse() {
    val valid = "<tool_call><function=a.b><parameter=q>1</parameter></function></tool_call>"
    val turn = QwenXmlToolParser.parse("$valid\nI ran it.\n<tool_call><function=c.d><parameter=r>2</parameter></function></tool_call>")
    check(turn.calls.map { it.name } == listOf("a.b", "c.d") && turn.refusals.isEmpty() && turn.text == "I ran it.") { turn.toString() }
}
