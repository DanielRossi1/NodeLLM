package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonObject
import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

internal class QuestionFixture(val decision: Decision = Decision.ALLOW, timeout: Long = 5000, toolClock: () -> Long = System::currentTimeMillis,
                                   store: ConversationStore = ConversationStore(), protocol: String = ToolProtocols.MINICPM_XML) : AutoCloseable {
    val scopes = setOf("inference:submit", "jobs:read", "jobs:cancel")
    val master = Identity("fixture-master", "native", Role.MASTER, scopes)
    val keys = KeyRegistry()
    val key = keys.issue(master, Channel.NATIVE, "first", scopes)
    val otherKey = keys.issue(master, Channel.NATIVE, "second", scopes)
    val first = keys.authenticate(key.secret)!!
    val other = keys.authenticate(otherKey.secret)!!
    val executions = AtomicInteger()
    val turns = CopyOnWriteArrayList<Pair<List<ChatMessage>, GenerationParameters>>()
    var finishReason = FinishReason.STOP
    var answer: (List<ChatMessage>, GenerationParameters) -> String = { messages, parameters ->
        if (parameters.tools.isEmpty() || messages.last().role == "tool") "42"
        else "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(6 * 7)</param></function>"
    }
    var execution: (Map<String, String>, () -> Boolean) -> ToolExecution = { _, _ -> ToolExecution("42") }
    val policy = ToolPolicy(mapOf("code.run" to decision))
    val broker = ToolBroker(policy, object : ToolExecutor {
        override fun definitions() = listOf(ToolDefinition("code.run", "JS", true, ""))
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
            executions.incrementAndGet(); return execution(arguments, cancelled)
        }
    }, keys::active, clock = toolClock)
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true, tools = true, toolProtocol = protocol))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            check(!cancelled()); turns += messages.toList() to parameters
            onText(answer(messages, parameters)); return GenerationOutcome(finishReason, 20, minOf(10, parameters.maximumTokens))
        }
        override fun close() = Unit
    }, keys::active)
    val conversations = ConversationEngine(jobs, broker, keys::active, store, timeout)
    val gateway = Gateway(keys, jobs, tools = broker, conversations = conversations, limiter = RequestRateLimiter.unlimited())
    fun submit(user: Identity = first, tokens: Int = 64) = conversations.submit(user,
        GenerationRequest(listOf(ChatMessage("user", "Calculate 6 * 7 using JavaScript")), "fixture", GenerationParameters(tokens, 0.0, approvalMode = "auto_allowed")), listOf("code.run"))["id"] as String
    fun result(id: String, user: Identity = first): JsonObject? = conversations.result(user, id)?.let { Gson().toJsonTree(it).asJsonObject }
    fun terminal(id: String, user: Identity = first): JsonObject {
        awaitQuestionCheck { result(id, user)?.get("state")?.asString in ConversationRun.terminalStates }
        return result(id, user)!!
    }
    override fun close() { conversations.close(); broker.close(); jobs.close() }
}

internal fun awaitQuestionCheck(condition: () -> Boolean) {
    val deadline = System.nanoTime() + 10_000_000_000L
    while (!condition()) { check(System.nanoTime() < deadline) { "Condition timed out" }; Thread.sleep(5) }
}
