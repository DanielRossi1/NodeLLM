package nodellm.gateway

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

/** The master is outside the client run caps: five outstanding master runs are admitted. */
private fun masterRunsAreNotCappedPerUser() {
    ConversationFixture().use { fixture ->
        val gate = CountDownLatch(1)
        fixture.answer = { _, _ -> check(gate.await(10, TimeUnit.SECONDS)); "42" }
        try {
            val ids = (1..5).map { fixture.submit(fixture.master, tools = emptyList()) }
            gate.countDown()
            ids.forEach { id -> check(fixture.terminal(id, fixture.master).get("state").asString == "COMPLETED") { "master run $id completes" } }
        } finally { gate.countDown() }
    }
}

/** A turn that meets a full queue waits for a place instead of failing the whole run. */
private fun queueFullTurnWaitsInsteadOfFailing() {
    ConversationFixture().use { fixture ->
        val gate = CountDownLatch(1)
        fixture.answer = { _, _ -> check(gate.await(10, TimeUnit.SECONDS)); "42" }
        try {
            val plain = GenerationRequest(listOf(ChatMessage("user", "hi")), "fixture", GenerationParameters(16))
            repeat(4) { fixture.jobs.submit(fixture.first, plain) }
            val runId = fixture.submit(tools = emptyList())
            Thread.sleep(400)
            val during = fixture.result(runId)
            check(during?.get("state")?.asString !in ConversationRun.terminalStates) { "run waits for a queue place instead of failing: $during" }
            gate.countDown()
            check(fixture.terminal(runId).get("state").asString == "COMPLETED") { "run completes once a place frees" }
        } finally { gate.countDown() }
    }
}

/** Preloads may rely on skills.read only under ALLOW: ASK needs approval per call. */
private fun skillPreloadRequiresAllow() {
    ConversationFixture(skillDecision = Decision.ASK).use { fixture ->
        check(!fixture.conversations.toolAllowed(fixture.first, BuiltinSkills.NAME)) { "ASK must not preload" }
    }
    ConversationFixture(skillDecision = Decision.DENY).use { fixture ->
        check(fixture.conversations.decision(fixture.first, BuiltinSkills.NAME) == Decision.DENY) { "DENY reported for the index gate" }
    }
    ConversationFixture().use { fixture ->
        check(fixture.conversations.toolAllowed(fixture.first, BuiltinSkills.NAME)) { "ALLOW may preload" }
    }
}

fun conversationStopChecks() {
    closeSurvivesRefusedStopWrite()
    unsavedResultsAreNotEvicted()
    purgedUserRunsLeaveMemory()
    masterRunsAreNotCappedPerUser()
    queueFullTurnWaitsInsteadOfFailing()
    skillPreloadRequiresAllow()
    println("ConversationStopChecks passed")
}

fun main() = conversationStopChecks()
