package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList

/** Answers in plain text and records how many tools each turn was offered. */
private class WaitBackend : InferenceBackend {
    @Volatile override var models: List<ModelCapabilities> = emptyList()
    val offered = CopyOnWriteArrayList<Int>()
    override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                          cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
        offered += parameters.tools.size; onText("42"); return GenerationOutcome(FinishReason.STOP, 20, 2)
    }
    override fun close() = Unit
}

private val toolModel = ModelCapabilities("fixture", true, tools = true, toolProtocol = ToolProtocols.MINICPM_XML)

private class WaitFixture(val backend: WaitBackend = WaitBackend(), store: ConversationStore = ConversationStore()) : AutoCloseable {
    val scopes = setOf("inference:submit", "jobs:read", "jobs:cancel")
    val keys = KeyRegistry()
    // The phone's master is a native identity that holds no API key; clients hold keys issued by the master.
    val master = Identity("wait-master", "native", Role.MASTER, scopes)
    val client = keys.authenticate(keys.issue(master, Channel.NATIVE, "waiting-client", scopes).secret)!!
    private val allowed: (Identity) -> Boolean = { identity -> identity.role == Role.MASTER || keys.active(identity) }
    var wanted = 0
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), backend, allowed, modelWanted = { wanted++ }, queuesWithoutModel = true)
    private val policy = ToolPolicy(mapOf("code.run" to Decision.ALLOW, BuiltinSkills.NAME to Decision.ALLOW))
    private val broker = ToolBroker(policy, object : ToolExecutor {
        override fun definitions() = listOf(ToolDefinition("code.run", "JS", true, ""))
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution("42")
    }, allowed)
    val conversations = ConversationEngine(jobs, broker, allowed, store, 5000)
    fun submit(identity: Identity, names: List<String> = listOf("code.run")): String = conversations.submit(identity,
        GenerationRequest(listOf(ChatMessage("user", "Calculate 6 * 7")), null, GenerationParameters(64, 0.0, approvalMode = "auto_allowed")), names)["id"] as String
    @Suppress("UNCHECKED_CAST")
    fun view(id: String, identity: Identity = master): Map<String, Any?>? = conversations.result(identity, id) as Map<String, Any?>?
    fun terminal(id: String, identity: Identity = master): Map<String, Any?> {
        awaitConversationCheck { (view(id, identity)?.get("state") as? String) in ConversationRun.terminalStates }
        return view(id, identity)!!
    }
    override fun close() { conversations.close(); broker.close(); jobs.close() }
}

private fun expectUnavailable(message: String, block: () -> Unit) {
    try { block() } catch (error: ToolUnavailable) { check(error.message == message) { error.message.toString() }; return }
    error("Expected ToolUnavailable: $message")
}

/** The master's run waits with the /api/jobs notice, the auto-load hook runs once, and the run starts with tools once a model is ready. */
private fun masterWaitsThenRunsWithTools() = WaitFixture().use { f ->
    val id = f.submit(f.master)
    awaitConversationCheck { f.view(id)?.get("waitingForModel") == true }
    check(f.view(id)?.get("state") == "QUEUED") { "A waiting run is queued" }
    check(f.wanted == 1) { "The master asks for its model once" }
    f.jobs.reconfigure { f.backend.models = listOf(toolModel) }
    val done = f.terminal(id)
    check(done["state"] == "COMPLETED" && done["output"] == "42") { done.toString() }
    check(done["waitingForModel"] == false && done["notice"] == null) { done.toString() }
    check(done["tools"] == listOf("code.run")) { "Tools come from the model that started the run" }
    check(f.backend.offered.single() == 1) { "The model was offered the run's tools" }
}

/** A loaded model without tool support answers without tools and says so in one line; the run is not failed. */
private fun toolLessModelAnswersWithNotice() = WaitFixture().use { f ->
    f.backend.models = listOf(ModelCapabilities("plain", true))
    val done = f.terminal(f.submit(f.master))
    check(done["state"] == "COMPLETED" && done["output"] == "42") { done.toString() }
    check(done["notice"] == NO_TOOLS_NOTICE && done["tools"] == emptyList<String>()) { done.toString() }
    check(f.backend.offered.single() == 0) { "No tools are offered to a model that cannot use them" }
}

/** Client runs keep their admission: no model or an unsupported model fails at once, as before. */
private fun clientRunsKeepAdmission() = WaitFixture().use { f ->
    expectUnavailable("No compatible model loaded") { f.submit(f.client) }
    check(f.wanted == 0) { "A client never starts a model load" }
    f.backend.models = listOf(ModelCapabilities("plain", true))
    expectUnavailable("This model template does not support the verified tools") { f.submit(f.client) }
}

/** Cancel while waiting ends the run as cancelled; a later load does not start it. */
private fun cancelWhileWaiting() = WaitFixture().use { f ->
    val id = f.submit(f.master)
    awaitConversationCheck { f.view(id)?.get("waitingForModel") == true }
    check(f.conversations.cancel(f.master, id)) { "The waiting run can be cancelled" }
    check(f.terminal(id)["state"] == "CANCELLED")
    f.jobs.reconfigure { f.backend.models = listOf(toolModel) }
    Thread.sleep(300)
    check(f.view(id)?.get("state") == "CANCELLED" && f.backend.offered.isEmpty()) { "A cancelled run never starts" }
}

/** A waiting run left in the journal by a stopped process is marked interrupted with the reason, never silently dropped. */
private fun restartMarksWaitingRunInterrupted() {
    val store = ConversationStore()
    WaitFixture(store = store).use { f ->
        val id = f.submit(f.master)
        awaitConversationCheck { f.view(id)?.get("waitingForModel") == true }
        val saved = store.read(f.master.userId, id)!!
        check(saved.get("state").asString == "INTERRUPTED") { saved.toString() }
        check(saved.get("error").asString.contains("before a model was loaded")) { saved.toString() }
    }
}

/** A master run parked for its model is not busy: automatic and manual loads pass while it waits, then the run completes. */
private fun waitingRunBlocksNoModelChange() = WaitFixture().use { f ->
    val id = f.submit(f.master)
    awaitConversationCheck { f.view(id)?.get("waitingForModel") == true }
    val gate = NodeActivity({ !f.jobs.idle() }, f.conversations::busy, { false })
    check(!gate.snapshot().getValue("conversations")) { "A run waiting for its model is not busy" }
    gate.requireIdle(insideModelTask = true)
    gate.requireIdle()
    f.jobs.reconfigure { f.backend.models = listOf(toolModel) }
    check(f.terminal(id)["state"] == "COMPLETED") { "The run completes once the model is loaded" }
}

fun conversationWaitChecks() {
    masterWaitsThenRunsWithTools()
    waitingRunBlocksNoModelChange()
    toolLessModelAnswersWithNotice()
    clientRunsKeepAdmission()
    cancelWhileWaiting()
    restartMarksWaitingRunInterrupted()
    println("ConversationWaitChecks passed")
}

fun main() = conversationWaitChecks()
