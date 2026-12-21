package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList

/** Per-step output reserve of Work runs (context/4, at least 1024) and continuation of a step cut by its limit. */
fun main() {
    check(ConversationBudget.stepReply(4096, 8192) == 2048 && ConversationBudget.stepReply(4096, 16384) == 4096)
    check(ConversationBudget.stepReply(4096, null) == 4096 && ConversationBudget.stepReply(4096, 2048) == 1024)
    check(ConversationBudget.stepReply(512, 8192) == 512) { "a reply below the floor is not raised" }

    val identity = Identity("master", "native", Role.MASTER, Scopes.user)
    val tool = ModelTool("project.read_file", "Read a file.", "path", "File path.")
    val request = GenerationRequest(listOf(ChatMessage("user", "x")), null, GenerationParameters(4096))
    val chat = ConversationRun(identity, request, listOf(tool), 8, 5000)
    check(chat.stepTokens(8192) == 4096 - 256 && chat.stepTokens(null) == chat.stepTokens(8192)) { "chat keeps the whole reply less its answer reserve, whatever the context" }
    val work = ConversationRun(identity, request, listOf(tool), 24, 5000, project = "p", outputBudget = 65_536)
    check(work.stepTokens(8192) == 2048 && work.stepTokens(null) == 4096 && work.stepTokens(32768) == 4096)
    check(ConversationParameters.prepare(work, work.stepTokens(8192)).let { it.maximumTokens == 2048 && it.reasoningReserve == 1024 })

    // Engine: a Work run on an 8192-token model gives every step 2048 tokens; a step cut mid-answer continues in the next step.
    val seen = CopyOnWriteArrayList<GenerationParameters>(); val transcripts = CopyOnWriteArrayList<List<ChatMessage>>()
    val keys = KeyRegistry(); val key = keys.issue(identity, Channel.NATIVE, "first", Scopes.user); val first = keys.authenticate(key.secret)!!
    val workspace = UserWorkspace()
    val broker = ToolBroker(ToolPolicy(mapOf(ProjectWriteTool.READ to Decision.ALLOW)), object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = error("No platform tool expected")
    }, keys::active, projects = workspace)
    var turns = 0
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true, tools = true, toolProtocol = ToolProtocols.MINICPM_XML, contextSize = 8192))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            seen += parameters; transcripts += messages; turns++
            return when (turns) {
                1 -> { onText("Part one of the answer"); GenerationOutcome(FinishReason.LENGTH, 20, 2048) }
                else -> { onText(" and the end."); GenerationOutcome(FinishReason.STOP, 30, 40) }
            }
        }
        override fun close() = Unit
    }, keys::active)
    val conversations = ConversationEngine(jobs, broker, keys::active, ConversationStore(), 5000)
    val gateway = Gateway(keys, jobs, workspace = workspace, tools = broker, conversations = conversations, limiter = RequestRateLimiter.unlimited())
    try {
        val project = JsonParser.parseString(gateway.dispatch("POST", "/api/projects", "Bearer ${key.secret}", "application/json",
            "{\"title\":\"Docs\"}".toByteArray()).body).asJsonObject["id"].asString
        val id = conversations.submit(first, GenerationRequest(listOf(ChatMessage("user", "Explain")), "fixture",
            GenerationParameters(4096, 0.0, approvalMode = "auto_allowed")), listOf(ProjectWriteTool.READ), project = project, steps = 24, calls = 20)["id"] as String
        awaitConversationCheck { (conversations.result(first, id) as Map<*, *>)["state"] in ConversationRun.terminalStates }
        val done = conversations.result(first, id) as Map<*, *>
        check(done["state"] == "COMPLETED") { "${done["state"]} ${done["error"]}" }
        check(done["output"] == "Part one of the answer and the end.") { "output was ${done["output"]}" }
        check(seen.map { it.maximumTokens } == listOf(2048, 2048)) { seen.map { it.maximumTokens }.toString() }
        check(transcripts[1].any { it.role == "tool" && it.name == "continuation" }) { "second step carries the continuation note" }
        check(transcripts[1].any { it.role == "assistant" && it.content == "Part one of the answer" }) { "second step keeps the cut turn" }
    } finally { conversations.close(); broker.close(); jobs.close() }

    // Chat keeps one reply: a cut answer is returned as it is, with no second step.
    turns = 0; seen.clear()
    val chatJobs = JobEngine(PriorityScheduler(QueuePolicy()), object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true, tools = true, toolProtocol = ToolProtocols.MINICPM_XML, contextSize = 8192))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            seen += parameters; turns++; onText("Part one"); return GenerationOutcome(FinishReason.LENGTH, 20, parameters.maximumTokens)
        }
        override fun close() = Unit
    }, keys::active)
    val chatConversations = ConversationEngine(chatJobs, broker, keys::active, ConversationStore(), 5000)
    try {
        val id = chatConversations.submit(first, GenerationRequest(listOf(ChatMessage("user", "Explain")), "fixture",
            GenerationParameters(4096, 0.0)), emptyList())["id"] as String
        awaitConversationCheck { (chatConversations.result(first, id) as Map<*, *>)["state"] in ConversationRun.terminalStates }
        val done = chatConversations.result(first, id) as Map<*, *>
        check(turns == 1) { "chat single reply changed: $turns turns" }
        check(seen.single().maximumTokens == 4096 - 256) { "chat reply budget changed: ${seen.single().maximumTokens}" }
        check(done["output"] == "Part one") { "chat reply output changed: ${done["output"]}" }
    } finally { chatConversations.close(); chatJobs.close() }
    println("Work step reserve checks passed: step reply is min(reply, max(1024, context/4)), chat unchanged, a cut Work answer continues")
}
