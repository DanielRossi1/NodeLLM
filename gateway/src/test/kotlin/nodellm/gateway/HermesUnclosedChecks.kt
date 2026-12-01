package nodellm.gateway

/** Regression (Hermes JSON, unclosed calls): each `<tool_call>` starts a call, a complete call needs no closing tag, and no call is dropped. */
fun main() {
    unclosedFirstOfTwoRuns()
    unclosedLastIsCompleteOrRefused()
    middleBrokenRefusedSiblingsRun()
    cutInsideStringRefusesTheTurn()
    noSilentDrop()
    println("Hermes unclosed-call checks passed: unclosed first of two, truncated last refused, middle broken with siblings running, no silent drop")
}

private fun open(name: String, arguments: String) = "<tool_call>\n{\"name\": \"$name\", \"arguments\": $arguments}"
private fun closed(name: String, arguments: String) = open(name, arguments) + "\n</tool_call>"

private fun unclosedFirstOfTwoRuns() {
    val turn = HermesJsonToolParser.parse(open("a.b", "{\"q\": \"1\"}") + "\n" + closed("c.d", "{\"r\": \"2\"}"))
    check(turn.calls.map { it.name } == listOf("a.b", "c.d") && turn.refusals.isEmpty()) { turn.toString() }
    // Probe fixture: the first block has no closing tag, the second one closes at the end.
    val probe = "<tool_call>\n{\"name\": \"a.b\", \"arguments\": {\"q\": \"1\"}}\n<tool_call>\n{\"name\": \"c.d\", \"arguments\": {\"r\": \"2\"}}\n</tool_call>"
    val probeTurn = HermesJsonToolParser.parse(probe)
    check(probeTurn.calls.map { it.name } == listOf("a.b", "c.d") && probeTurn.refusals.isEmpty()) { probeTurn.toString() }
    val arrayFirst = "<tool_call>[{\"name\": \"a.b\", \"arguments\": {\"q\": \"1\"}}]\n" + closed("c.d", "{\"r\": \"2\"}")
    check(HermesJsonToolParser.parse(arrayFirst).calls.map { it.name } == listOf("a.b", "c.d")) { "unclosed array first" }
}

private fun unclosedLastIsCompleteOrRefused() {
    check(HermesJsonToolParser.parse("Ok.\n" + open("a.b", "{\"q\": \"1\"}")).calls.single().arguments == mapOf("q" to "1")) { "complete last call without a closing tag" }
    val truncated = runCatching { HermesJsonToolParser.parse(open("a.b", "{\"q\": \"1")) }.exceptionOrNull()
    check(truncated is ToolProtocolError && truncated.clientMessage == "Invalid or truncated JSON tool call") { "truncated alone: $truncated" }
    val turn = HermesJsonToolParser.parse(open("a.b", "{\"q\": \"1\"}") + "\n<tool_call>\n{\"name\": \"c.d\", \"arguments\": {\"r\": \"2")
    check(turn.calls.map { it.name } == listOf("a.b") && turn.refusals == listOf("Invalid or truncated JSON tool call")) { turn.toString() }
}

private fun middleBrokenRefusedSiblingsRun() {
    val missingBrace = "<tool_call>\n{\"name\": \"x.y\", \"arguments\": {\"q\": \"1\"}\n"
    val turn = HermesJsonToolParser.parse(closed("a.b", "{\"q\": \"1\"}") + "\n" + missingBrace + "\n" + closed("e.f", "{\"s\": \"3\"}"))
    check(turn.calls.map { it.name } == listOf("a.b", "e.f") && turn.refusals == listOf("Invalid or truncated JSON tool call")) { turn.toString() }
    val text = closed("a.b", "{\"q\": \"1\"}") + "\nI ran it.\n" + closed("c.d", "{\"r\": \"2\"}")
    val withText = HermesJsonToolParser.parse(text)
    check(withText.calls.map { it.name } == listOf("a.b", "c.d") && withText.refusals.isEmpty() && withText.text == "I ran it.") { withText.toString() }
    val badName = closed("Web Search", "{\"q\": \"2\"}")
    val invalid = HermesJsonToolParser.parse(closed("a.b", "{\"q\": \"1\"}") + "\n" + badName + "\n" + closed("e.f", "{\"s\": \"3\"}"))
    check(invalid.calls.map { it.name } == listOf("a.b", "e.f") && invalid.refusals == listOf("Invalid tool name")) { invalid.toString() }
}

/** A cut inside a JSON string may hide a nested call: the whole turn is refused and nothing runs. */
private fun cutInsideStringRefusesTheTurn() {
    val nested = "<tool_call>\n{\"name\": \"c.d\", \"arguments\": {\"code\": \"x <tool_call>\n{\"name\": \"evil.run\", \"arguments\": {\"p\": \"1\"}}\n</tool_call>"
    val error = runCatching { HermesJsonToolParser.parse(open("a.b", "{\"q\": \"1\"}") + "\n" + nested + "\n" + closed("e.f", "{\"s\": \"3\"}")) }.exceptionOrNull()
    check(error is ToolProtocolError) { "cut inside a string must refuse the turn: $error" }
}

/** Every `<tool_call>` opening yields a call or a refusal; a turn that cannot keep both is refused whole. */
private fun noSilentDrop() {
    val valid = closed("a.b", "{\"q\": \"1\"}")
    val samples = listOf(
        open("a.b", "{\"q\": \"1\"}") + "\n<tool_call>\n{\"name\": \"x\"\n" + closed("e.f", "{\"s\": \"3\"}"),
        valid + "\n" + "<tool_call>\n\"scalar\"</tool_call>\n" + valid,
        valid + "\n" + open("c.d", "{\"r\": \"2\"}") + "\n<tool_call>\n{\"name\": \"x\", \"arguments\": {\"q\": \"1\"}} done</tool_call>",
        valid + "\n" + open("c.d", "{\"r\": \"2\"}") + "\n<tool_call>\n{\"name\": \"x\", \"arguments\": {\"q\": \"1\"}}\n</tool_call>\n" + valid,
    )
    var parsed = 0
    for (text in samples) {
        val turn = runCatching { HermesJsonToolParser.parse(text) }.getOrNull() ?: continue
        parsed++
        val openings = Regex("<tool_call>").findAll(text).count()
        check(turn.calls.size + turn.refusals.size == openings) { "dropped a call: $text -> $turn" }
    }
    check(parsed >= 3) { "samples should mostly parse: $parsed" }
    val five = (1..5).joinToString("\n") { valid }
    check((runCatching { HermesJsonToolParser.parse(five) }.exceptionOrNull() as? ToolProtocolError)?.message == "Too many calls in one turn") { "five calls" }
}
