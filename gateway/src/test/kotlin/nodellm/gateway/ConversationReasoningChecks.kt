package nodellm.gateway

/** Model reasoning of tool turns is kept for display, never executed, and survives a restart. */
fun main() {
    check(MiniCpmToolParser.parse("<think>Uso JavaScript.</think>\n<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">1</param></function>").reasoning == "Uso JavaScript.")
    check(MiniCpmToolParser.parse("<think></think>Ciao").let { it.reasoning == null && it.text == "Ciao" })
    check(MiniCpmToolParser.parse("Senza ragionamento").reasoning == null)
    val store = ConversationStore()
    ConversationFixture(store = store).use { fixture ->
        fixture.answer = { messages, parameters ->
            if (parameters.tools.isEmpty() || messages.last().role == "tool") "<think>Il risultato è 42, lo comunico.</think>Fa 42."
            else "<think>Serve un calcolo: <function name=\"evil\"> qui è solo testo.</think><function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(6 * 7)</param></function>"
        }
        val id = fixture.submit()
        val result = fixture.terminal(id)
        check(result["state"].asString == "COMPLETED" && result["output"].asString == "Fa 42.") { result }
        val reasoning = result.getAsJsonArray("reasoning").map { it.asString }
        check(reasoning == listOf("Serve un calcolo: <function name=\"evil\"> qui è solo testo.", "Il risultato è 42, lo comunico.")) { reasoning.toString() }
        check(fixture.executions.get() == 1) { "Markup inside reasoning must never become a call" }
        check(fixture.conversations.list(fixture.first).none { (it as Map<*, *>).containsKey("reasoning") }) { "Listings stay small" }
    }
    for (qwen in listOf(false,true)) ConversationFixture(protocol=if(qwen) nodellm.core.ToolProtocols.QWEN_XML else nodellm.core.ToolProtocols.MINICPM_XML, prefilled=qwen).use { fixture ->
        val call=if(qwen) "<tool_call><function=code.run><parameter=language>javascript</parameter><parameter=code>print(6*7)</parameter></function></tool_call>" else "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(6*7)</param></function>"
        fixture.answer={ _,parameters -> if(parameters.tools.isNotEmpty()) call+call else (if(qwen) "" else "<think>")+"Final check.</think>42" }
        val result=fixture.terminal(fixture.submit(tokens=256))
        check(result["state"].asString=="COMPLETED" && result["output"].asString=="42") { result }
        check(result.getAsJsonArray("reasoning").map { it.asString }==listOf("Final check."))
        check(fixture.executions.get()==1 && fixture.turns.size==2) { "Duplicate call stays unexecuted; closure must not bypass reasoning separation" }
    }
    println("Conversation reasoning checks passed: explicit/prefilled reasoning also after tool closure, no duplicate execution, inert markup and bounded listings")
}
