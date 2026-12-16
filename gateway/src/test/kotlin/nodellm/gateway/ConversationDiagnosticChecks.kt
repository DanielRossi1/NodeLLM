package nodellm.gateway

import nodellm.core.*
import java.io.File

/** Regression (22 November, phone): with Code execution selected in a new chat the model answered "391" without calling the tool. */
fun main() {
    val code = CodeRunTool.schema()
    val search = ModelTool("web.search", "Search the web.", "query", "Search words.")
    val withCode = ToolCallInstructions.apply(GenerationParameters(tools = listOf(code)), ToolProtocols.MINICPM_XML).skillContext
    check(ToolCallInstructions.execution() in withCode && "call code.run" in withCode) { "execution rule missing" }
    check(ToolCallInstructions.execution() !in ToolCallInstructions.apply(GenerationParameters(tools = listOf(search))).skillContext) { "rule leaked" }
    check(ToolCallInstructions.execution() !in ToolCallInstructions.apply(GenerationParameters()).skillContext) { "rule without tools" }
    val generic = ToolCallInstructions.apply(GenerationParameters(tools = listOf(code)), ToolProtocols.GENERIC).skillContext
    check(ToolCallInstructions.execution() in generic && "- code.run:" in generic) { "generic protocol lost the rule" }

    // Whole path: the selected tool reaches the model prompt as a schema and a MiniCPM call is parsed and executed.
    val directory = File("build/execution-check-store").apply { deleteRecursively(); mkdirs() }
    ConversationFixture(store = ConversationStore(directory)).use { fixture ->
        val id = fixture.submit()
        val result = fixture.terminal(id)
        check(result.get("state").asString == "COMPLETED") { result.toString() }
        check(fixture.executions.get() == 1) { "the code tool did not run" }
        val (_, parameters) = fixture.turns.first()
        check(parameters.tools.map { it.name } == listOf("code.run")) { "schema not offered: ${parameters.tools}" }
        check(ToolCallInstructions.execution() in parameters.skillContext) { "execution rule not in the system prompt" }
        // Every model turn of the run is recorded with its counts; timings are absent when the runtime reports none.
        val turns = result.getAsJsonArray("turnTimings")
        check(turns.size() == 2 && turns[0].asJsonObject.get("step").asInt == 1 && turns[1].asJsonObject.get("step").asInt == 2) { turns.toString() }
        check(turns[0].asJsonObject.get("promptTokens").asInt == 20 && !turns[0].asJsonObject.has("prefillMs")) { turns.toString() }
    }
    val timings = GenerationTimings(prefillMs = 1200, decodeMs = 800, reasoningTokens = 14, reusedTokens = 900)
    check(timings.view() == mapOf("prefillMs" to 1200, "decodeMs" to 800, "reasoningTokens" to 14, "reusedTokens" to 900, "majorFaults" to 0, "prefixSource" to 0, "prefillMajorFaults" to 0, "decodeMajorFaults" to 0))
    // Stored answers accept only counts under the known keys; text or unknown keys are refused.
    val message = com.google.gson.JsonParser.parseString("{\"type\":\"assistant\",\"text\":\"ok\",\"timings\":{\"prefillMs\":12,\"turns\":2}}").asJsonObject
    WorkspaceMessage.validate(message)
    WorkspaceMessage.validate(com.google.gson.JsonParser.parseString("{\"type\":\"assistant\",\"text\":\"ok\",\"timings\":{\"promptTokens\":2300,\"turns\":2}}").asJsonObject)
    // Decode speed needs the generated-token count: it is stored with the timings (23 November).
    WorkspaceMessage.validate(com.google.gson.JsonParser.parseString("{\"type\":\"assistant\",\"text\":\"ok\",\"timings\":{\"decodeMs\":800,\"completionTokens\":40,\"turns\":1}}").asJsonObject)
    // Phase page-fault counters produced by the runtime must be storable (regression: history was not saved).
    WorkspaceMessage.validate(com.google.gson.JsonParser.parseString("{\"type\":\"assistant\",\"text\":\"ok\",\"timings\":{\"prefillMajorFaults\":1,\"decodeMajorFaults\":0,\"majorFaults\":1,\"turns\":1}}").asJsonObject)
    for (bad in listOf("{\"prefillMs\":\"slow\"}", "{\"prefillMs\":-1}", "{\"note\":1}", "[1]"))
        check(runCatching { WorkspaceMessage.validate(com.google.gson.JsonParser.parseString("{\"type\":\"assistant\",\"text\":\"ok\",\"timings\":$bad}").asJsonObject) }.isFailure) { bad }
    // Per-turn tail, computed when the latest turn is rendered: the drawing hint and the code reminder appear only when they apply.
    val now = java.time.ZonedDateTime.of(2026, 11, 23, 10, 0, 0, 0, java.time.ZoneId.of("Europe/Rome"))
    val asked = "Disegna un grafico delle vendite"
    val tailWithCode = TurnTail.render(now, "low", TurnTail.drawingHint(asked, VisualOutputFormat.NONE), codeTools = true)
    check(TurnTail.CODE_REMINDER in tailWithCode && tailWithCode.endsWith("The node's local time is 10:00 (Europe/Rome, UTC+01:00; UTC 09:00). ${TurnTail.LANGUAGE}"))
    check(tailWithCode.contains(DeliberationGuidance.depth("low")) && VisualFormatting.hint(asked).isNotBlank() && VisualFormatting.hint(asked) in tailWithCode)
    check(TurnTail.CODE_REMINDER.length <= 140 && ToolCallInstructions.execution().contains("exact computation"))
    val withoutCode = TurnTail.render(now, "high", "", codeTools = false)
    check(TurnTail.CODE_REMINDER !in withoutCode && withoutCode.contains(DeliberationGuidance.depth("high")))
    check(TurnTail.drawingHint(asked, VisualOutputFormat.CHART).isEmpty() && TurnTail.drawingHint("Ciao", VisualOutputFormat.NONE).isEmpty())
    // The chart and diagram examples leave the system text: the short pointer is added only when a turn needs it.
    check(!ResponseFormatting.CONTEXT.contains("\"values\":[2,3]") && VisualFormatting.POINTER !in ResponseFormatting.CONTEXT)
    check(VisualFormatting.hint(asked).contains("\"values\":[2,3]") && VisualFormatting.hint("Disegna un diagramma del processo").contains("\"edges\""))
    // Executor-neutral reminder; the code.run schema states the Python runtime limits (no os or sys, stdlib subset, pytest only for test files).
    check("code.run" !in TurnTail.CODE_REMINDER && "code tool" in TurnTail.CODE_REMINDER)
    val pythonDescription = requireNotNull(ModelToolCatalog.description("code.run")) { "code.run schema missing" }
    check("exact" in pythonDescription && "json" in pythonDescription && "pytest" in pythonDescription && "Python:" in pythonDescription)
    println("Conversation diagnostic checks passed: code selection offers the schema and rule, a MiniCPM call runs once, each turn records its counts, and the tail is per turn")
}
