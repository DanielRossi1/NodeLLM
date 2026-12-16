package nodellm.gateway

import nodellm.core.Decision
import nodellm.core.Identity
import nodellm.core.ModelCapabilities
import nodellm.core.Role
import nodellm.core.Scopes
import nodellm.core.ToolPolicy

/** Host check: math.calc (the default-chat calculator): evaluation table, refused input, the broker path and the default-chat offer. Nothing here runs code. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    fun value(expression: String): String = MathTool.execute(master, mapOf("expression" to expression)) { false }.output
    fun refused(expression: String, reason: String): Boolean = runCatching { MathTool.validate(mapOf("expression" to expression)) }.exceptionOrNull()
        .let { it is IllegalArgumentException && it.message.orEmpty().contains(reason) }

    // Evaluation: the arithmetic the small model got wrong (17*23 answered 329 on the phone) and the grammar around it.
    check(value("17*23") == "391") { "17*23 is 391" }
    check(value("2+3*4") == "14" && value("(2+3)*4") == "20" && value("10-4-3") == "3") { "precedence, parentheses, associativity" }
    check(value("2^3^2") == "512" && value("-2^2") == "-4" && value("--3") == "3" && value("-(2+3)") == "-5") { "power and unary signs" }
    check(value("7 % 3") == "1" && value("-7 % 3") == "-1") { "remainder keeps the dividend's sign" }
    check(value("0.1+0.2") == "0.3" && value("1000000 * 1000000") == "1000000000000") { "decimal and large products are exact" }
    check(value("sqrt(16)") == "4" && value("round(3.14159, 2)") == "3.14" && value("max(4, 2, 9)") == "9" && value("abs(-3.5)") == "3.5") { "functions" }
    check(refused("1/0", "Division by zero") && refused("5 % 0", "Division by zero")) { "division by zero is a clear error" }
    check(refused("sqrt(-1)", "negative") && refused("2^0.5", "whole number")) { "domain errors are explicit" }
    check(refused("", "empty") && refused("   ", "empty")) { "an empty expression" }
    check(refused("2+", "ends unexpectedly") && refused("2 * (3", "Expected ')'") && refused("2 3", "Unexpected '3' at position 3")) { "malformed input" }
    check(refused("1..2", "Invalid number") && refused("1e5", "Unexpected 'e'") && refused("foo", "Unknown name 'foo'")) { "bad numbers and names" }

    // No code injection: every payload is an unexpected character or an unknown function, never executed.
    check(refused("__import__('os').system('id')", "Unexpected '_' at position 1")) { "a Python payload is refused" }
    check(refused("1;rm -rf /", "Unexpected ';' at position 2")) { "a shell payload is refused" }
    check(refused("print(1)", "Unknown function 'print'") && refused("system(1)", "Unknown function 'system'")) { "unknown functions are refused" }
    check(refused("`id`", "Unexpected '`'") && refused("\"x\"", "Unexpected '\"'")) { "quoting is refused" }

    // Bounds: length, nesting and result size end at once, with a message the model can act on.
    check(value("1+".repeat(99) + "1") == "100" && refused("1+".repeat(100) + "1", "longer than 200 characters")) { "200 characters are accepted, 201 are refused" }
    check(refused("(".repeat(65) + "1" + ")".repeat(65), "nests deeper than 64")) { "65 levels of nesting are refused" }
    check(refused("(9^999)^999", "10^±1000") && refused("9^9^9", "between -1000 and 1000")) { "huge results and exponents are refused" }
    val started = System.nanoTime()
    check(listOf("9^9^9", "9^999^9", "2^1000^2").all { abuse -> runCatching { value(abuse) }.isFailure } && (System.nanoTime() - started) / 1_000_000 < 1_000) {
        "abuse cases fail within one second"
    }

    // The tool contract: one argument, nothing else; read-only, ready, and described for the model.
    check(MathTool.readOnly && MathTool.definition.ready && MathTool.schema.name == MathTool.NAME && MathTool.schema.argument == "expression") { "read-only, ready, one argument" }
    check(MathTool.schema.description.contains("do not compute by hand") && MathTool.schema.description.length <= 240) { "the description tells the model to call it, briefly" }
    check(runCatching { MathTool.validate(mapOf("expression" to "1", "extra" to "2")) }.exceptionOrNull()?.message == "math.calc takes only expression") { "extra arguments are refused" }
    check(runCatching { MathTool.validate(emptyMap()) }.isFailure) { "a call without expression is refused" }

    // Through the broker: the policy decides, the run is recorded, and a malformed expression is refused at submit.
    val executor = object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = error("platform tool not expected")
    }
    ToolBroker(ToolPolicy(mapOf(MathTool.NAME to Decision.ALLOW)), executor, { true }, nodeTools = listOf(MathTool)).use { broker ->
        check(ModelToolCatalog.select(broker, master, listOf(MathTool.NAME)).single().name == MathTool.NAME) { "offered as a schema" }
        check(broker.definitions(master).single { it["id"] == MathTool.NAME }["policy"] == Decision.ALLOW.name) { "the policy lists it as allowed" }
        val run = broker.submit(master, MathTool.NAME, mapOf("expression" to "17*23"))
        awaitConversationCheck { broker.result(master, run["id"] as String)?.get("state") == "COMPLETED" }
        val result = broker.result(master, run["id"] as String)!!["result"] as ToolExecution
        check(result.output == "391" && !result.failed) { "the broker returns 391" }
        check(runCatching { broker.submit(master, MathTool.NAME, mapOf("expression" to "2+")) }.exceptionOrNull() is IllegalArgumentException) { "a malformed expression is refused at submit" }
    }
    ToolBroker(ToolPolicy(mapOf(MathTool.NAME to Decision.DENY)), executor, { true }, nodeTools = listOf(MathTool)).use { broker ->
        check(runCatching { ModelToolCatalog.select(broker, master, listOf(MathTool.NAME)) }.exceptionOrNull() is ToolUnavailable) { "a denied calculator is not offered" }
        check(runCatching { broker.submit(master, MathTool.NAME, mapOf("expression" to "1")) }.exceptionOrNull() is ToolDenied) { "a denied calculator is refused" }
    }

    // The default-chat offer: with the composer's default tools the calculator is offered; with tools off, or only a Work tool, it is not.
    check(ConversationRoutes.automatic(listOf("skills.read", "user.ask"), false, false, false).contains(MathTool.NAME)) { "a default chat offers math.calc" }
    check(ConversationRoutes.automatic(emptyList(), false, false, false).none { it == MathTool.NAME }) { "no tools requested, no math.calc" }
    check(ConversationRoutes.automatic(listOf("web.search"), false, false, false).none { it == MathTool.NAME }) { "a web-only request is not a default chat" }
    val defaults = ToolPolicy(mapOf(BuiltinSkills.NAME to Decision.ALLOW, UserQuestion.NAME to Decision.ALLOW, MathTool.NAME to Decision.ALLOW))
    ToolBroker(defaults, executor, { true }, skills = BuiltinSkills { null }, nodeTools = listOf(MathTool)).use { broker ->
        val on = ModelCapabilities(id = "model", text = true, tools = true)
        check(DefaultChatTools.offered(broker, master, on).map { it.name } == listOf(BuiltinSkills.NAME, UserQuestion.NAME, MathTool.NAME)) { "the default turn offers skills.read, user.ask and math.calc" }
        check(DefaultChatTools.offered(broker, master, ModelCapabilities(id = "model", text = true, tools = false)).isEmpty()) { "a model without tools offers none" }
    }
    println("Math tool checks passed: evaluation table, injection and bound refusals, contract, broker policy and default-chat offer")
}
