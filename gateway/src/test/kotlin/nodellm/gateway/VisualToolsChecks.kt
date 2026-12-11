package nodellm.gateway

import nodellm.core.Decision
import nodellm.core.Identity
import nodellm.core.NodeInstructions
import nodellm.core.Role
import nodellm.core.Scopes
import nodellm.core.ToolPolicy

/** Built-in visual tools validate data at the broker and return canonical blocks; invalid shapes never execute. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val chart = """{"type":"bar","title":"Sales","x":["Q1","Q2"],"series":[{"name":"2026","values":[12,null]}],"unit":"kEUR"}"""
    val chartResult = ChartTool.execute(master, mapOf("data" to chart), { false })
    check(chartResult.output.startsWith("```chart\n") && chartResult.output.endsWith("\n```"))
    check(chartResult.output.indexOf("\"type\"") < chartResult.output.indexOf("\"title\"") && "\"values\":[12,null]" in chartResult.output) { chartResult.output }
    val diagram = """{"title":"Flow","nodes":[{"id":"a","label":"Start","shape":"round"},{"id":"b","label":"End"}],"edges":[{"from":"a","to":"b"}]}"""
    val diagramResult = DiagramTool.execute(master, mapOf("data" to diagram), { false })
    check(diagramResult.output.startsWith("```diagram\n") && "\"shape\":\"box\"" in diagramResult.output && "\"label\":\"\"" in diagramResult.output) { diagramResult.output }
    check("chart.create" in NodeInstructions.HARNESS && "returned block unchanged" in NodeInstructions.HARNESS)

    for (bad in listOf(
        """{"type":"pie","title":"Bad","x":["A"],"series":[{"name":"S","values":[-1]}]}""",
        """{"type":"bar","title":"Bad","x":["A","B"],"series":[{"name":"S","values":[1]}]}""",
        """{"type":"bar","title":"Bad","x":["A"],"series":[{"name":"S","values":["1"]}],"extra":true}""",
        """{"type":"bar","title":"Bad","x":["A"],"series":[{"name":"S","values":[1e999]}]}"""
    )) check(runCatching { ChartTool.validate(mapOf("data" to bad)) }.isFailure) { "invalid chart accepted: $bad" }
    for (bad in listOf(
        """{"nodes":[{"id":"a"},{"id":"a"}]}""",
        """{"nodes":[{"id":"a"}],"edges":[{"from":"a","to":"missing"}]}""",
        """{"direction":"XX","nodes":[{"id":"a"}]}"""
    )) check(runCatching { DiagramTool.validate(mapOf("data" to bad)) }.isFailure) { "invalid diagram accepted: $bad" }

    check(ConversationRoutes.automatic(emptyList(), false, false, false, "chart") == listOf(ChartTool.NAME))
    check(ConversationRoutes.automatic(emptyList(), false, false, false, "diagram") == listOf(DiagramTool.NAME))
    check(ConversationRoutes.automatic(emptyList(), false, false, false, null).none { it == ChartTool.NAME || it == DiagramTool.NAME })

    val executor = object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = error("platform tool not expected")
    }
    ToolBroker(ToolPolicy(mapOf(ChartTool.NAME to Decision.ALLOW, DiagramTool.NAME to Decision.ALLOW)), executor, { true },
        nodeTools = listOf(ChartTool, DiagramTool)).use { broker ->
        check(ModelToolCatalog.select(broker, master, listOf(ChartTool.NAME)).single().name == ChartTool.NAME)
        val run = broker.submit(master, ChartTool.NAME, mapOf("data" to chart))
        awaitConversationCheck { broker.result(master, run["id"] as String)?.get("state") == "COMPLETED" }
        val result = broker.result(master, run["id"] as String)!!["result"] as ToolExecution
        check(result.output == chartResult.output && result.metadata["kind"] == "chart")
    }
    ToolBroker(ToolPolicy(mapOf(ChartTool.NAME to Decision.DENY)), executor, { true }, nodeTools = listOf(ChartTool)).use { broker ->
        check(runCatching { ModelToolCatalog.select(broker, master, listOf(ChartTool.NAME)) }.exceptionOrNull() is ToolUnavailable)
        check(runCatching { broker.submit(master, ChartTool.NAME, mapOf("data" to chart)) }.exceptionOrNull() is ToolDenied)
    }
    println("Visual tool checks passed: chart/diagram validation, canonical blocks, broker policy, automatic offer only on drawing requests")
}
