package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonObject
import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

internal class ConversationFixture(val decision: Decision = Decision.ALLOW, timeout: Long = 5000,
                                   store: ConversationStore = ConversationStore(), protocol: String = ToolProtocols.MINICPM_XML,
                                   private val reserveTokens: Boolean = false,
                                   previous: ConversationFixture? = null,
                                   skillReader: BuiltinSkills? = null,
                                   writer: ((String, String, Map<String, Any?>) -> Unit)? = null,
                                   prefilled: Boolean = false,
                                   /** Also offers the project write tool, so a run can be bound to a Work project. */
                                   projectTools: Boolean = false,
                                   /** Master rule for skills.read in this fixture. */
                                   skillDecision: Decision = Decision.ALLOW,
                                   /** Node tools offered beside code.run, such as the MCP tools, with their own rules. */
                                   nodeTools: List<NodeTool> = emptyList(), rules: Map<String, Decision> = emptyMap()) : AutoCloseable {
    val scopes = setOf("inference:submit", "jobs:read", "jobs:cancel")
    val master = Identity("fixture-master", "native", Role.MASTER, scopes)
    // A restart keeps the same key registry, as the persisted key records do on the device.
    val keys: KeyRegistry = previous?.keys ?: KeyRegistry()
    val key: IssuedKey = previous?.key ?: keys.issue(master, Channel.NATIVE, "first", scopes)
    val otherKey: IssuedKey = previous?.otherKey ?: keys.issue(master, Channel.NATIVE, "second", scopes)
    val first = keys.authenticate(key.secret)!!
    val other = keys.authenticate(otherKey.secret)!!
    val executions = AtomicInteger()
    val turns = CopyOnWriteArrayList<Pair<List<ChatMessage>, GenerationParameters>>()
    var finishReason = FinishReason.STOP
    /** Completion tokens a generation reports as spent, capped by its limit; a test spends the whole limit to exhaust a budget. */
    var spend: (GenerationParameters) -> Int = { 10 }
    var answer: (List<ChatMessage>, GenerationParameters) -> String = { messages, parameters ->
        if (parameters.tools.isEmpty() || messages.last().role == "tool") "42"
        else "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(6 * 7)</param></function>"
    }
    var execution: (Map<String, String>, () -> Boolean) -> ToolExecution = { _, _ -> ToolExecution("42") }
    val policy = ToolPolicy(mapOf("code.run" to decision, BuiltinSkills.NAME to skillDecision) + rules + if (projectTools) mapOf(ProjectWriteTool.NAME to Decision.ALLOW) else emptyMap())
    val broker = ToolBroker(policy, object : ToolExecutor {
        override fun definitions() = listOf(ToolDefinition("code.run", "JS", true, ""))
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
            executions.incrementAndGet(); return execution(arguments, cancelled)
        }
    }, { it == master || keys.active(it) }, skills = skillReader, projects = if (projectTools) UserWorkspace() else null, nodeTools = nodeTools)
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true, tools = true, toolProtocol = protocol, prefilledReasoning = prefilled))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            check(!cancelled()); turns += messages.toList() to parameters
            onText(answer(messages, parameters)); return GenerationOutcome(finishReason, 20, minOf(spend(parameters), parameters.maximumTokens))
        }
        override fun close() = Unit
    }, { it == master || keys.active(it) }, admission = { identity, request ->
        if (reserveTokens) keys.reserve(identity, request.parameters.maximumTokens) else TokenLease {}
    })
    val conversations = ConversationEngine(jobs, broker, { it == master || keys.active(it) }, store, timeout, writer = writer ?: { user, id, data -> store.save(user, id, data) })
    val gateway = Gateway(keys, jobs, tools = broker, conversations = conversations, limiter = RequestRateLimiter.unlimited())
    fun submit(user: Identity = first, tokens: Int = 64, tools: List<String> = listOf("code.run")) = conversations.submit(user,
        GenerationRequest(listOf(ChatMessage("user", "Calculate 6 * 7 using JavaScript")), "fixture", GenerationParameters(tokens, 0.0, approvalMode = "auto_allowed")), tools)["id"] as String
    fun result(id: String, user: Identity = first): JsonObject? = conversations.result(user, id)?.let { Gson().toJsonTree(it).asJsonObject }
    fun terminal(id: String, user: Identity = first): JsonObject {
        awaitConversationCheck { result(id, user)?.get("state")?.asString in ConversationRun.terminalStates }
        return result(id, user)!!
    }
    override fun close() { conversations.close(); broker.close(); jobs.close() }
}

/** Upper bound for a fixture generation to wait on its test's gate; every test counts its gate down in finally, so this never decides a pass or a fail. */
internal const val GATE_SECONDS = 30L

internal fun awaitConversationCheck(condition: () -> Boolean) {
    val deadline = System.nanoTime() + 10_000_000_000L
    while (!condition()) { check(System.nanoTime() < deadline) { "Condition timed out" }; Thread.sleep(5) }
}
