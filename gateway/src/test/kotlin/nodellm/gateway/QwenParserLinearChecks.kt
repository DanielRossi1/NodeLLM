package nodellm.gateway

import kotlin.random.Random

/** Adversarial Qwen blocks must fail fast (audit S2 F5), and valid blocks must still parse exactly as generated. */
private fun adversarialBlocksFailFast() {
    for (parameters in listOf(40, 200, 2_000)) {
        val truncated = "<tool_call>\n<function=f>\n" + "<parameter=a>x</parameter>\n".repeat(parameters)
        val start = System.nanoTime()
        val error = runCatching { QwenXmlToolParser.parse(truncated) }.exceptionOrNull()
        val millis = (System.nanoTime() - start) / 1_000_000
        println("$parameters unclosed parameters: ${error?.javaClass?.simpleName} in $millis ms")
        check(error is ToolProtocolError) { "Truncated call was not refused: $error" }
        check(millis < 2_000) { "$parameters parameters took $millis ms" }
    }
    val mixedWithProse = "Ok.\n<tool_call>\n<function=f>" + "\n<parameter=p>v</parameter> </parameter> <parameter=q>".repeat(40)
    check(runCatching { QwenXmlToolParser.parse(mixedWithProse) }.exceptionOrNull() is ToolProtocolError)
}

/** Generated valid calls (one to four parameters, values with markup-like text but no closing tag) parse back exactly. */
private fun validCallsParseExactly() {
    val random = Random(7)
    val alphabet = listOf("a", "<", ">", "\n", " ", "</param", "<parameter", "</function>", "x=1", "</")
    repeat(500) { round ->
        val names = (1..random.nextInt(1, 5)).map { "p${it}_${random.nextInt(100)}" }.distinct()
        val values = names.associateWith { buildString { repeat(random.nextInt(0, 12)) { append(alphabet[random.nextInt(alphabet.size)]) } }.trim('\n') }
        val call = "<tool_call>\n<function=svc.run>\n" + names.joinToString("") { "<parameter=$it>\n${values.getValue(it)}\n</parameter>\n" } + "</function>\n</tool_call>"
        val turn = QwenXmlToolParser.parse("Let me run it.\n$call")
        check(turn.calls.size == 1 && turn.calls[0].name == "svc.run" && turn.calls[0].arguments == values) { "Round $round changed a valid call" }
    }
    println("500 seeded valid Qwen calls parse back with the same names and arguments")
}

/** A literal closing tag inside a value is refused: the lazy version could split it, the linear version does not. */
private fun closingTagInsideValueIsRefused() {
    val call = "<tool_call><function=f><parameter=a>x</parameter> y</parameter></function></tool_call>"
    check(runCatching { QwenXmlToolParser.parse(call) }.exceptionOrNull() is ToolProtocolError)
    println("A literal </parameter> inside a value is refused with a protocol error")
}

/** Regression: each loop iteration copied the rest of the output, and the call limit was checked only at the end, so 131 KB of
 *  short calls cost about 100 MB of copies. Now the scan is index-based and the fifth call stops the parse at once. */
private fun manyShortCallsStopAtTheLimit() {
    val call = "<tool_call><function=f><parameter=a>x</parameter></function></tool_call>\n"
    val oversize = call.repeat(131_072 / call.length)
    check(oversize.toByteArray().size <= 131_072) { "fixture must pass the size check" }
    val error = runCatching { QwenXmlToolParser.parse(oversize) }.exceptionOrNull()
    check(error is ToolProtocolError && error.message == "Too many calls in one turn") { "$error" }
    val best = (1..3).minOf { _ ->
        val start = System.nanoTime(); runCatching { QwenXmlToolParser.parse(oversize) }
        (System.nanoTime() - start) / 1_000_000
    }
    println("131 KB of short calls refused in $best ms")
    check(best < 200) { "131 KB of short calls took $best ms" }
    check(QwenXmlToolParser.parse(call.repeat(4)).calls.size == 4) { "four calls remain valid" }
    check(runCatching { QwenXmlToolParser.parse(call.repeat(5)) }.exceptionOrNull() is ToolProtocolError) { "five calls are refused" }
}

fun main() {
    adversarialBlocksFailFast()
    validCallsParseExactly()
    closingTagInsideValueIsRefused()
    manyShortCallsStopAtTheLimit()
    println("Qwen linear parser checks passed: fast refusal of adversarial blocks and exact valid parses")
}
