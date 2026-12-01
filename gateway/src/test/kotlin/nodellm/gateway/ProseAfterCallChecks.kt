package nodellm.gateway

/**
 * Regression (BUG-042 parser round, Qwen and Hermes): prose after a closed call is visible text and the call runs; `<function=`
 * without the `<tool_call>` wrapper is a call; the negative cases keep their refusals: truncated values, implicit closes followed
 * by prose, markup in prose, and fences (a fenced call with prose after it is an example, not executed).
 */
fun main() {
    closedCallWithProseRuns()
    proseBeforeAndAfterKeepsOrder()
    wrapperlessFunctionRuns()
    proseAfterCallRefusalsStayPerCall()
    fencedCallWithProseAfterIsRefused()
    hermesProseAfterClosedCallRuns()
    println("Prose-after-call checks passed: closed call with prose runs, wrapperless <function= runs, markup, truncation, implicit close and fences still refused")
}

private const val CALL = "<tool_call><function=web.search><parameter=query>x</parameter></function></tool_call>"
private const val BARE = "<function=web.search><parameter=query>x</parameter></function>"
private fun refused(block: () -> Any) = runCatching { block() }.exceptionOrNull() is ToolProtocolError

private fun closedCallWithProseRuns() {
    val turn = QwenXmlToolParser.parse("$CALL\nOra verifico.")
    check(turn.calls.map { it.name } == listOf("web.search") && turn.text == "Ora verifico." && turn.refusals.isEmpty()) { turn.toString() }
    val tight = QwenXmlToolParser.parse("$CALL Ora verifico.")
    check(tight.calls.size == 1 && tight.text == "Ora verifico.") { tight.toString() }
    // Prose after a closed call is refused when it carries call markup or a fence; the call itself is then refused too.
    for (tail in listOf("\n<parameter=r>x</parameter>", "\n```\nprosa", "\n</tool_call>")) {
        check(refused { QwenXmlToolParser.parse("$CALL$tail") }) { "markup or fence after a call must be refused: $tail" }
    }
    // A new bare `<function=` after a call is its own segment: refused alone, and the first call still runs.
    val bare = QwenXmlToolParser.parse("$CALL\n<function=evil.run>")
    check(bare.calls.map { it.name } == listOf("web.search") && bare.refusals.size == 1) { bare.toString() }
    // Only explicitly closed calls take prose: an implicit close followed by text is a refusal, as before.
    check(refused { QwenXmlToolParser.parse("<tool_call><function=web.search><parameter=query>x</parameter>\nOra verifico.") }) { "implicit close plus prose" }
}

private fun proseBeforeAndAfterKeepsOrder() {
    val turn = QwenXmlToolParser.parse("Prima.\n$CALL\nDopo.")
    check(turn.calls.size == 1 && turn.text == "Prima.\nDopo.") { turn.toString() }
    val two = QwenXmlToolParser.parse("$CALL\nFra le due.\n$CALL")
    check(two.calls.size == 2 && two.text == "Fra le due.") { two.toString() }
}

private fun wrapperlessFunctionRuns() {
    val turn = QwenXmlToolParser.parse("Ecco.\n$BARE\nFine.")
    check(turn.calls.map { it.name } == listOf("web.search") && turn.text == "Ecco.\nFine.") { turn.toString() }
    val two = QwenXmlToolParser.parse("<function=a.b><parameter=q>1</parameter></function>\n<function=c.d><parameter=r>2</parameter></function>")
    check(two.calls.map { it.name } == listOf("a.b", "c.d")) { two.toString() }
    check(refused { QwenXmlToolParser.parse("<function=Web Search><parameter=query>x</parameter></function>") }) { "invalid name without wrapper" }
}

/** A truncated call beside a valid one: the valid call runs, the truncated one is refused alone. */
private fun proseAfterCallRefusalsStayPerCall() {
    val turn = QwenXmlToolParser.parse("$CALL\n<tool_call><function=web.search><parameter=query>1</parameter>\n<parameter=r>part")
    check(turn.calls.size == 1 && turn.refusals.size == 1) { turn.toString() }
    check(refused { QwenXmlToolParser.parse("<tool_call><function=web.search><parameter=query>1</parameter></function></tool_call>\n<parameter=r>part") }) { "truncated tail" }
}

/** Fenced examples: a fence after the call is layout, but a fenced call with prose after it is an example and is not executed. */
private fun fencedCallWithProseAfterIsRefused() {
    check(QwenXmlToolParser.parse("```xml\n$CALL\n```").calls.size == 1) { "fenced call alone keeps its current behaviour" }
    check(refused { QwenXmlToolParser.parse("Esempio:\n```xml\n$CALL\n```\nQuesto e' un esempio.") }) { "fenced example followed by prose" }
    check(refused { QwenXmlToolParser.parse("```xml\n$CALL\nprosa") }) { "unclosed fence followed by prose" }
}

private fun hermesProseAfterClosedCallRuns() {
    val json = "<tool_call>\n{\"name\": \"web.search\", \"arguments\": {\"query\": \"x\"}}\n</tool_call>"
    val turn = HermesJsonToolParser.parse("$json\nOra verifico.")
    check(turn.calls.map { it.name } == listOf("web.search") && turn.text == "Ora verifico.") { turn.toString() }
    check(refused { HermesJsonToolParser.parse("<tool_call>\n{\"name\": \"web.search\", \"arguments\": {\"query\": \"x\"}}\nOra verifico.") }) { "implicit close plus prose" }
    check(refused { HermesJsonToolParser.parse("```json\n$json\nprosa") }) { "fenced hermes call followed by prose" }
}
