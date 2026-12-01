package nodellm.gateway

/** Regression (MiniCPM, unclosed calls): each `<function name=` starts a call, a call closes implicitly after its complete parameters, and no call is dropped. */
fun main() {
    unclosedFirstOfTwoRuns()
    truncatedLastIsRefusedSiblingRuns()
    middleBrokenRefusedSiblingsRun()
    cutInsideValueRefusesTheTurn()
    noSilentDrop()
    println("MiniCPM unclosed-call checks passed: unclosed first of two, truncated last refused, middle broken with siblings running, no silent drop")
}

private fun open(name: String, vararg params: Pair<String, String>) = "<function name=\"$name\">" +
    params.joinToString("") { "<param name=\"${it.first}\">${it.second}</param>" }
private fun closed(name: String, vararg params: Pair<String, String>) = open(name, *params) + "</function>"

private fun unclosedFirstOfTwoRuns() {
    val turn = MiniCpmToolParser.parse(open("a.b", "q" to "1") + "\n" + closed("c.d", "r" to "2"))
    check(turn.calls.map { it.name } == listOf("a.b", "c.d") && turn.refusals.isEmpty()) { turn.toString() }
    // Probe fixture: the first call has no closing tag and both calls must run.
    val probe = "<function name=\"a.b\"><param name=\"q\">1</param>\n<function name=\"c.d\"><param name=\"r\">2</param></function>"
    val probeTurn = MiniCpmToolParser.parse(probe)
    check(probeTurn.calls.map { it.name } == listOf("a.b", "c.d") && probeTurn.refusals.isEmpty()) { probeTurn.toString() }
    check(MiniCpmToolParser.parse(open("a.b", "q" to "1") + "\n" + open("c.d", "r" to "2")).calls.size == 2) { "two unclosed calls" }
}

private fun truncatedLastIsRefusedSiblingRuns() {
    val turn = MiniCpmToolParser.parse(closed("a.b", "q" to "1") + "\n<function name=\"c.d\"><param name=\"r\">partial")
    check(turn.calls.map { it.name } == listOf("a.b") && turn.refusals == listOf("Invalid or truncated XML call")) { turn.toString() }
    val second = MiniCpmToolParser.parse(closed("a.b", "q" to "1") + "\n" + open("c.d", "r" to "2") + "\n<param name=\"s\">partial")
    check(second.calls.map { it.name } == listOf("a.b") && second.refusals.size == 1) { "truncated second parameter: $second" }
    check(runCatching { MiniCpmToolParser.parse("<function name=\"c.d\"><param name=\"r\">partial") }.exceptionOrNull() is ToolProtocolError) { "truncated alone" }
}

private fun middleBrokenRefusedSiblingsRun() {
    val turn = MiniCpmToolParser.parse(closed("a.b", "q" to "1") + "\n" + closed("Web Search", "q" to "2") + "\n" + closed("e.f", "s" to "3"))
    check(turn.calls.map { it.name } == listOf("a.b", "e.f") && turn.refusals.size == 1) { turn.toString() }
    val text = closed("a.b", "q" to "1") + "\nI ran it.\n" + closed("c.d", "r" to "2")
    val withText = MiniCpmToolParser.parse(text)
    check(withText.calls.map { it.name } == listOf("c.d") && withText.refusals == listOf("Text outside the XML call")) { withText.toString() }
    val fenced = MiniCpmToolParser.parse("```xml\n" + closed("a.b", "q" to "1") + "\n```\n" + closed("c.d", "r" to "2") + "\n```")
    check(fenced.calls.size == 2 && fenced.refusals.isEmpty()) { "fence markers between calls are layout" }
}

/** A call start inside a value cannot be told from nested markup, so a value cut by the next start refuses the whole turn. */
private fun cutInsideValueRefusesTheTurn() {
    val nested = "<function name=\"c.d\"><param name=\"r\">x <function name=\"evil.run\"><param name=\"p\">1</param></function>"
    val error = runCatching { MiniCpmToolParser.parse(closed("a.b", "q" to "1") + "\n" + nested + "\n" + closed("e.f", "s" to "3")) }.exceptionOrNull()
    check(error is ToolProtocolError) { "cut inside a value must refuse the turn: $error" }
}

/** Every `<function name=` opening yields a call or a refusal; more than four refusals refuse the whole turn. */
private fun noSilentDrop() {
    val valid = closed("a.b", "q" to "1")
    val samples = listOf(
        open("a.b", "q" to "1") + "\n<function name=\"x.y\"><param name=\"q\">1</param>\n" + closed("e.f", "s" to "3"),
        valid + "\n<function name=\"Bad Name\"><param name=\"q\">1</param></function>\n" + valid,
        valid + "\n<function name=\"c.d\"><param name=\"r\">2</param><param name=\"s\">partial",
        valid + "\n" + closed("c.d", "r" to "2") + " trailing\n" + valid,
    )
    var parsed = 0
    for (text in samples) {
        val turn = runCatching { MiniCpmToolParser.parse(text) }.getOrNull() ?: continue
        parsed++
        val openings = Regex("<function name=").findAll(text).count()
        check(turn.calls.size + turn.refusals.size == openings) { "dropped a call: $text -> $turn" }
    }
    check(parsed >= 3) { "samples should mostly parse: $parsed" }
    val broken = (1..5).joinToString("\n") { closed("Bad Name", "q" to "$it") }
    check((runCatching { MiniCpmToolParser.parse(broken + "\n" + valid) }.exceptionOrNull() as? ToolProtocolError)?.message == "Too many calls in one turn") { "five refusals" }
    check((runCatching { MiniCpmToolParser.parse((1..5).joinToString("\n") { valid }) }.exceptionOrNull() as? ToolProtocolError)?.message == "Too many calls in one turn") { "five calls" }
}
