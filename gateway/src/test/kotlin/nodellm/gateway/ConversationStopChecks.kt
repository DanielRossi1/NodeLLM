package nodellm.gateway

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import nodellm.core.*

/** Refused disk writes: a stop still completes, unsaved results are never evicted, and a purged user's runs leave memory. */
private fun closeSurvivesRefusedStopWrite() {
    val scopes = setOf("inference:submit", "jobs:read", "jobs:cancel")
    val keys = KeyRegistry()
    val master = Identity("stop-master", "native", Role.MASTER, scopes)
    val allowed: (Identity) -> Boolean = { identity -> identity.role == Role.MASTER || keys.active(identity) }
    val backend = object : InferenceBackend {
        override val models: List<ModelCapabilities> = emptyList()
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit) = GenerationOutcome(FinishReason.STOP)
        override fun close() = Unit
    }
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), backend, allowed, queuesWithoutModel = true)
    val broker = ToolBroker(ToolPolicy(emptyMap()), object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution("")
    }, allowed)
    val refusing = AtomicBoolean(false)
    val store = ConversationStore()
    val conversations = ConversationEngine(jobs, broker, allowed, store, 5000,
        writer = { user, id, data -> if (refusing.get()) throw IOException("disk full") else store.save(user, id, data) })
    try {
        val id = conversations.submit(master, GenerationRequest(listOf(ChatMessage("user", "hi")), null, GenerationParameters(64, 0.0)), emptyList())["id"] as String
        awaitConversationCheck { (conversations.result(master, id) as Map<*, *>?)?.get("waitingForModel") == true }
        refusing.set(true)
        conversations.close() // must return normally although the stop cannot be written
        val view = conversations.result(master, id) as Map<*, *>
        check(view["state"] == "INTERRUPTED" && view["persistenceError"] == ConversationRun.UNSAVED_RESULT) { "$view" }
        check(runCatching { conversations.submit(master, GenerationRequest(listOf(ChatMessage("user", "again")), null, GenerationParameters(8, 0.0)), emptyList()) }
            .exceptionOrNull() is IllegalStateException) { "a closed engine accepts no run" }
    } finally { broker.close(); jobs.close() }
}

/** A finished run whose terminal write was refused stays in memory: the disk would show an older state. */
private fun unsavedResultsAreNotEvicted() {
    val store = ConversationStore()
    ConversationFixture(store = store, writer = { user, id, data ->
        if (data["state"] in ConversationRun.terminalStates) throw IOException("disk full") else store.save(user, id, data)
    }).use { fixture ->
        val ids = (1..64).map { fixture.terminal(fixture.submit(tools = emptyList())) }.map { it.get("id").asString }
        check(runCatching { fixture.submit(tools = emptyList()) }.exceptionOrNull() is QueueFull) { "the full journal refuses a new run" }
        val kept = fixture.result(ids.first())!!
        check(kept.get("state").asString == "COMPLETED" && kept.has("persistenceError")) { "$kept" }
    }
}

/** Purging a user removes that user's finished runs from memory, so their transcripts are not served after the erase. */
private fun purgedUserRunsLeaveMemory() {
    val store = ConversationStore()
    ConversationFixture(store = store).use { fixture ->
        val id = fixture.terminal(fixture.submit(tools = emptyList())).get("id").asString
        check(fixture.result(id) != null) { "the finished run is served before the purge" }
        fixture.conversations.stopUser(fixture.first.userId)
        store.purge(fixture.first.userId)
        check(fixture.result(id) == null) { "a purged user's run is still served" }
    }
}

fun conversationStopChecks() {
    closeSurvivesRefusedStopWrite()
    unsavedResultsAreNotEvicted()
    purgedUserRunsLeaveMemory()
    println("ConversationStopChecks passed")
}

fun main() = conversationStopChecks()
