package nodellm.core

/**
 * Built-in tools in the prompt: the block names only the enabled tools, and only while mcp.call is offered; its example is built from
 * the first enabled tool; the compute rule names calc when it is enabled; the snapshot kind and the signature carry the enabled set.
 */
fun main() {
    val mcp = setOf("mcp.call")
    val chat = setOf("skills.read", "user.ask")
    val four = listOf(BuiltinToolHint("calc", listOf("expression")), BuiltinToolHint("utc_time", emptyList()),
        BuiltinToolHint("word_count", listOf("text")), BuiltinToolHint("device_status", emptyList()))
    val exampleCalc = "Example: mcp.call {\"server\":\"builtin\",\"tool\":\"calc\",\"arguments\":{\"expression\":\"...\"}}."
    val exactBlock = "Built-in tools (call with mcp.call, server \"builtin\"): calc(expression), utc_time(), word_count(text), device_status(). " +
        "Use tools, not memory: arithmetic (calc), UTC time (utc_time), word, line or character counts (word_count), battery or storage " +
        "(device_status). $exampleCalc"
    fun block(text: String): String? = text.split("\n\n").firstOrNull { it.startsWith("Built-in tools") }
    fun harness(offered: Set<String>, builtin: List<BuiltinToolHint>, canAsk: Boolean = false) =
        NodeInstructions.harness(offered, skillsListed = false, canAsk = canAsk, builtinTools = builtin)

    // Absent without mcp.call, with no enabled tool, and in the default text.
    check(block(harness(chat, four, canAsk = true)) == null) { "no block without mcp.call, even with enabled tools" }
    check(block(harness(mcp, emptyList())) == null) { "no block when the built-in server has no enabled tool" }
    check(block(NodeInstructions.HARNESS) == null && block(harness(chat, emptyList())) == null) { "default text names no built-in tool" }
    check(!NodeInstructions.HARNESS.contains("Example: mcp.call") && !harness(chat, four).contains("Example: mcp.call")) { "the example needs mcp.call and a block" }

    // Exact text with the four local tools; the example is built from the first enabled tool.
    check(block(harness(mcp, four)) == exactBlock) { "the block names the four local tools exactly: ${block(harness(mcp, four))}" }
    check(exactBlock.length <= 360) { "block within about 90 tokens: ${exactBlock.length} characters" }
    check(block(harness(mcp, listOf(four[2])))== "Built-in tools (call with mcp.call, server \"builtin\"): word_count(text). " +
        "Use tools, not memory: word, line or character counts (word_count). Example: mcp.call {\"server\":\"builtin\",\"tool\":\"word_count\",\"arguments\":{\"text\":\"...\"}}.") {
        "only the enabled word_count is named, with its own example"
    }
    check(block(harness(mcp, listOf(four[1])))?.endsWith("Example: mcp.call {\"server\":\"builtin\",\"tool\":\"utc_time\",\"arguments\":{}}.") == true) {
        "a tool without arguments gets an empty arguments object"
    }

    // Disabled tools are not named anywhere in the prompt, and the cases follow the enabled set.
    val calcAndStatus = block(harness(mcp, listOf(four[0], four[3])))!!
    check(calcAndStatus.contains("device_status()") && !calcAndStatus.contains("utc_time") && !calcAndStatus.contains("word_count")) { "disabled tools are not named: $calcAndStatus" }
    check(!harness(mcp, listOf(four[0])).contains("utc_time") && !harness(mcp, listOf(four[0])).contains("word_count")) { "the rubric names only enabled tools" }
    val withServices = block(harness(mcp, four + listOf(BuiltinToolHint("calendar_events", listOf("days")))))
    check(withServices == exactBlock.replace("device_status()", "device_status(), calendar_events(days)").replace("(device_status).", "(device_status), reading calendar events (calendar_events).")) { "an ON service is named with its arguments: $withServices" }
    val optional = block(harness(mcp, listOf(BuiltinToolHint("alarm_set", listOf("hour", "minute", "label?", "days?")))))
    check(optional?.startsWith("Built-in tools (call with mcp.call, server \"builtin\"): alarm_set(hour, minute, label?, days?).") == true &&
        optional.endsWith("Example: mcp.call {\"server\":\"builtin\",\"tool\":\"alarm_set\",\"arguments\":{\"hour\":\"...\",\"minute\":\"...\"}}.")) { "optional arguments stay out of the example: $optional" }
    val clock = block(harness(mcp, listOf(BuiltinToolHint("timer_set", listOf("seconds", "label")), BuiltinToolHint("alarm_set", listOf("hour", "minute")))))
    check(clock?.contains("Use tools, not memory: countdown timers for a duration (timer_set), alarms at a clock time such as 7:30 (alarm_set).") == true) { "clock tools get a use case: $clock" }
    check(block(harness(mcp, four))?.let { b -> listOf("calendar", "contacts", "location", "network").none { it in b } } == true) { "OFF services are never named" }

    // Regression: an alarm to cancel ("Annulla la sveglia") must name alarm_dismiss as the tool, or the model refuses in prose.
    val dismiss = block(harness(mcp, listOf(BuiltinToolHint("alarm_set", listOf("hour", "minute")), BuiltinToolHint("alarm_dismiss", listOf("hour?", "minute?", "label?")))))
    check(dismiss?.contains("cancelling, deleting or turning off an alarm (alarm_dismiss)") == true) { "alarm_dismiss gets a use case: $dismiss" }
    val reading = block(harness(mcp, listOf(BuiltinToolHint("calendar_events", listOf("days")), BuiltinToolHint("sensors_read", listOf("sensor?")))))
    check(reading?.contains("reading calendar events (calendar_events)") == true && reading.contains("sensor readings (sensors_read)")) { "read tools get a use case: $reading" }

    // Compute rule: the one rubric line names math.calc only when this turn offers it; the built-in calc does not change the line.
    val compute = "Compute: when math.calc is offered, call it for arithmetic."
    check(harness(setOf("math.calc"), emptyList()).contains("$compute Answer directly: greetings")) { "compute names math.calc when offered" }
    check(harness(setOf("math.calc", "code.run"), emptyList()).contains("Compute: when math.calc is offered, call it for arithmetic, and a code tool for counting or dates. Answer directly:")) { "a code tool keeps counting and dates" }
    val builtinOnly = harness(mcp, four)
    check(!builtinOnly.contains("math.calc") && builtinOnly.contains("Compute: when a code tool is offered, call it for exact arithmetic, counting or dates. Answer directly:")) { "the built-in calc keeps the tool-agnostic compute line" }
    check(!harness(chat, four).contains("math.calc")) { "no math line without math.calc" }
    check(NodeInstructions.HARNESS.split("Compute:").size == 2) { "the compute rule is defined once" }
    check(NodeInstructions.HARNESS.contains("Compute: when math.calc is offered, call it for arithmetic, and a code tool for counting or dates. Answer directly: greetings, definitions, " +
        "translations, stable general knowledge and simple creative requests. If the user asks why you did not search or ask, say which tools this chat offers and what you did instead.")) { "default compute line is unchanged" }

    // Snapshot kind and signature: the enabled set is part of the prefix identity; the default chat set stays the chat kind.
    fun tool(name: String) = ModelTool(name, "Tool $name.", "argument", "Argument.")
    val chatTools = listOf(tool("skills.read"), tool("user.ask"), tool("mcp.call"))
    check(PrefixSignature.kindOf(listOf(tool("skills.read"), tool("user.ask"), tool("math.calc"))) == PrefixSignature.CHAT) { "the plain chat kind is the default set with math.calc" }
    check(PrefixSignature.kindOf(listOf(tool("skills.read"), tool("user.ask"))) != PrefixSignature.CHAT) { "the chat kind needs math.calc" }
    check(PrefixSignature.kindOf(chatTools, four) != PrefixSignature.kindOf(chatTools, four.drop(1))) { "one switched tool changes the kind" }
    check(PrefixSignature.kindOf(chatTools, four) == PrefixSignature.kindOf(chatTools.reversed(), four)) { "the kind ignores tool order" }
    check(PrefixSignature.kindOf(chatTools, emptyList()) == PrefixSignature.kindOf(chatTools) && PrefixSignature.kindOf(chatTools) != PrefixSignature.CHAT) { "no built-in tools keeps the tool-only kind" }
    check(PrefixSignature.kindOf(chatTools, four, listOf("docs")) != PrefixSignature.kindOf(chatTools, four)) { "an external server changes the kind" }
    val signature = PrefixSignature.of(GenerationParameters(tools = chatTools, cacheOwner = "owner", builtinTools = four, externalServers = listOf("docs", "a\nb")), 7, PrefixRate(3, 9))
    check(PrefixSignature.decode(signature.encode()) == signature && signature.warmUpParameters().builtinTools == four) { "the built-in set survives a snapshot round trip" }
    check(signature.warmUpParameters().externalServers == listOf("docs", "a\nb")) { "a warm-up replays the external server names" }
    check(FieldCodec.decode(signature.encode())[0] == "prefix-signature-7") { "snapshot version 7" }

    // The engine cap: at most the local server's tools, and no duplicate name.
    check(runCatching { GenerationParameters(builtinTools = List(BuiltinToolHint.MAXIMUM + 1) { BuiltinToolHint("t$it", emptyList()) }) }.isFailure) { "more built-in tools than the server has are refused" }
    // Regression: the node ships 16 built-in tools; with more than the old cap of 8 switched on every run failed with "Conversation failed.".
    check(runCatching { GenerationParameters(builtinTools = List(16) { BuiltinToolHint("t$it", emptyList()) }) }.isSuccess) { "all 16 built-in tools fit a request" }
    check(runCatching { GenerationParameters(builtinTools = listOf(four[0], four[0])) }.isFailure) { "duplicate built-in names are refused" }
    println("Built-in prompt block checks passed: block only with mcp.call and enabled tools, example from the first enabled tool, cases only for enabled tools, size cap, one compute rule, prefix kind and snapshot carry the sets")
}
