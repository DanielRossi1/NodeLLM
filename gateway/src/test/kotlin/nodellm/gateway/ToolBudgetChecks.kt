package nodellm.gateway

import nodellm.core.*

/** Regressions (review, 17 October): the catalog accepts the shared tool limit; research keeps its 12-call budget. No native backend. */
private fun catalogReview() {
    val owner = Identity("owned-budget-review", "native", Role.MASTER, Scopes.user)
    val nodes = (1..13).map { index -> object : NodeTool {
        override val definition = ToolDefinition("review.tool_$index", "Owned tool", true, "")
        override val schema = ModelTool(definition.id, "Owned schema", "input", "Literal input")
        override val readOnly = true
        override fun validate(arguments: Map<String, String>) = Unit
        override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution =
            error("Catalog selection must never execute a tool")
    } }
    ToolBroker(ToolPolicy(nodes.associate { it.definition.id to Decision.ALLOW }), object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution =
            error("No executor call expected")
    }, { true }, nodeTools = nodes).use { broker ->
        check(MAXIMUM_TOOLS_PER_REQUEST >= nodes.size)
        check(ModelToolCatalog.select(broker, owner, nodes.map { it.definition.id }).size == nodes.size)
    }
}

private fun researchReview() {
    ConversationFixture().use { fixture ->
        fixture.execution = { arguments, _ -> ToolExecution(arguments.getValue("code")) }
        fixture.answer = { messages, _ ->
            val completed = messages.count { it.role == "tool" }
            if (completed < 7) "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(${completed + 1})</param></function>"
            else "Done after seven distinct calls"
        }
        val id = fixture.conversations.submit(fixture.first,
            GenerationRequest(listOf(ChatMessage("user", "Owned seven-step budget fixture")), "fixture",
                GenerationParameters(512, 0.0, approvalMode = "auto_allowed")), listOf("code.run"),
            steps = DeepResearch.STEPS, calls = DeepResearch.CALLS)["id"] as String
        val terminal = fixture.terminal(id)
        check(fixture.executions.get() == 7) { "Expected seven distinct executions with research budget, got ${fixture.executions.get()}: $terminal" }
        check(fixture.turns[6].second.tools.isNotEmpty()) { "Research schemas disappeared at six calls" }
    }
}

fun main() {
    val failures = listOf("catalog" to ::catalogReview, "research" to ::researchReview).mapNotNull { (name, test) ->
        runCatching(test).exceptionOrNull()?.let { "$name: ${it.message}" }
    }
    check(failures.isEmpty()) { failures.joinToString("\n") }
    println("Tool budget review passed: 13 allowed schemas and seventh distinct research call")
}
