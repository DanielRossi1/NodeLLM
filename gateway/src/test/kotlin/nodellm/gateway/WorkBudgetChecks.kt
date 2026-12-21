package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList

/** Output budget of agentic runs: Work steps get one reply each within a larger total; chat keeps one reply for the run. */
fun main() {
    check(ConversationBudget.runTokens(4096, 24, work = true) == 65_536 && ConversationBudget.runTokens(4096, 4, work = true) == 16_384)
    check(ConversationBudget.runTokens(4096, 24, work = false) == null && ConversationBudget.runTokens(70_000, 2, work = true) == 70_000)

    val identity = Identity("master", "native", Role.MASTER, Scopes.user)
    val tool = ModelTool("project.read_file", "Read a file.", "path", "File path.")
    val request = GenerationRequest(listOf(ChatMessage("user", "x")), null, GenerationParameters(4096))
    val chat = ConversationRun(identity, request, listOf(tool), 8, 5000)
    // A chat run keeps one budget and holds a tenth of it (at most 256 tokens) back for a reasoning resume.
    check(chat.runTokens == 4096 && !chat.reservesToolCall() && chat.answerReserve == 256 && chat.stepTokens(null) == 4096 - 256)
    check(ConversationParameters.prepare(chat, chat.stepTokens(null)).let { it.reasoningReserve == 0 && it.tools.size == 1 }) { "chat step keeps its reasoning and tools" }

    val work = ConversationRun(identity, request, listOf(tool), 24, 5000, project = "p", outputBudget = 65_536)
    check(work.reservesToolCall() && work.runTokens == 65_536 && work.stepTokens(null) == 4096)
    check(ConversationParameters.prepare(work, work.stepTokens(null)).let { it.reasoningReserve == 1024 && it.tools.size == 1 && it.maximumTokens == 4096 }) { "tool step reserves a call" }
    work.completionTokens = 65_536 - 500
    check(work.remainingTokens() == 500 && work.stepTokens(null) == 500)
    check(ConversationParameters.prepare(work, work.stepTokens(null)).let { it.reasoningReserve == 0 && it.tools.isEmpty() && it.maximumTokens == 500 }) { "a nearly spent run answers without tools" }

    // Through the engine: 17 tool steps of up to 4096 tokens use the 65536 total; the 18th answers with the 536 left, without tools.
    val seen = CopyOnWriteArrayList<GenerationParameters>()
    var turns = 0
    val keys = KeyRegistry(); val firstKey = keys.issue(identity, Channel.NATIVE, "first", Scopes.user); val first = keys.authenticate(firstKey.secret)!!
    val workspace = UserWorkspace()
    val policy = ToolPolicy(mapOf(ProjectWriteTool.NAME to Decision.ALLOW, ProjectWriteTool.READ to Decision.ALLOW))
    val broker = ToolBroker(policy, object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = error("No platform tool expected")
    }, keys::active, projects = workspace)
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true, tools = true, toolProtocol = ToolProtocols.MINICPM_XML))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            seen += parameters; turns++
            if (parameters.tools.isEmpty()) { onText("Done."); return GenerationOutcome(FinishReason.STOP, 20, 100) }
            onText(if (turns == 1) "<function name=\"project.write_file\"><param name=\"path\">docs/a.md</param><param name=\"content\">x</param></function>"
                else "<function name=\"project.read_file\"><param name=\"path\">docs/a.md</param></function>")
            return GenerationOutcome(FinishReason.STOP, 20, if (turns <= 16) 4000 else 1000)
        }
        override fun close() = Unit
    }, keys::active)
    val conversations = ConversationEngine(jobs, broker, keys::active, ConversationStore(), 5000)
    val gateway = Gateway(keys, jobs, workspace = workspace, tools = broker, conversations = conversations, limiter = RequestRateLimiter.unlimited())
    try {
        val created = JsonParser.parseString(gateway.dispatch("POST", "/api/projects", "Bearer ${firstKey.secret}", "application/json",
            "{\"title\":\"Docs\"}".toByteArray()).body).asJsonObject["id"].asString
        val id = conversations.submit(first, GenerationRequest(listOf(ChatMessage("user", "Fix docs/a.md")), "fixture",
            GenerationParameters(4096, 0.0, approvalMode = "auto_allowed")), listOf(ProjectWriteTool.NAME, ProjectWriteTool.READ),
            project = created, steps = 24, calls = 20)["id"] as String
        awaitConversationCheck { (conversations.result(first, id) as Map<*, *>)["state"] in ConversationRun.terminalStates }
        val done = conversations.result(first, id) as Map<*, *>
        check(done["state"] == "COMPLETED" && done["steps"] == 18 && done["calls"] == 17) { "${done["state"]} ${done["steps"]} ${done["calls"]} ${done["error"]}" }
        check(seen.map { it.maximumTokens } == List(16) { 4096 } + listOf(1536, 536)) { seen.map { it.maximumTokens }.toString() }
        check(seen.take(17).all { it.reasoningReserve == 1024 && it.tools.isNotEmpty() } && seen.last().let { it.tools.isEmpty() && it.reasoningReserve == 0 }) { "reserve and closing" }
    } finally { conversations.close(); broker.close(); jobs.close() }
    println("Work budget checks passed: Work total is steps x reply up to 65536, steps get one reply each with a tool-call reserve, chat keeps one budget, a spent run answers without tools")
}
