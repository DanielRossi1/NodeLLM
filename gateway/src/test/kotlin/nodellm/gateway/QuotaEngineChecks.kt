package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

fun main() {
    val master = Identity("master", "native", Role.MASTER, emptySet())
    val keys = KeyRegistry()
    val issued = keys.issue(master, Channel.NATIVE, "quota-client", setOf("inference:submit", "jobs:read", "jobs:cancel"),
        ClientSettings(maximumTokens = 16, dailyTokenLimit = 32))
    val identity = keys.authenticate(issued.secret)!!
    val entered = CountDownLatch(1); val release = CountDownLatch(1)
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("test", true))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            entered.countDown(); check(release.await(5, TimeUnit.SECONDS))
            return GenerationOutcome(FinishReason.STOP, 3, 5)
        }
        override fun close() {}
    }
    JobEngine(PriorityScheduler(QueuePolicy()), backend, keys::active,
        admission = { actor, request -> keys.reserve(actor, request.parameters.maximumTokens) }).use { engine ->
        val request = GenerationRequest.parse("""{"prompt":"test","parameters":{"maximumTokens":16}}""".toByteArray())
        val running = engine.submit(identity, request)
        check(entered.await(5, TimeUnit.SECONDS))
        val pending = engine.submit(identity, request)
        check(runCatching { engine.submit(identity, request) }.exceptionOrNull() is UsageLimit)
        check(engine.adminJobs(master, Channel.NATIVE).size == 2)
        check(engine.adminCancel(master, Channel.NATIVE, pending.id))
        check(keys.details(master, Channel.NATIVE).single().second.usedTokens == 16L)
        release.countDown()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (engine.result(identity, running.id)?.get("state") != JobState.COMPLETED) {
            check(System.nanoTime() < deadline); Thread.sleep(5)
        }
        val usage = keys.details(master, Channel.NATIVE).single().second
        check(usage.usedTokens == 5L && usage.promptTokens == 3L)
        check(runCatching { engine.adminCancel(identity, Channel.HTTP, running.id) }.isFailure)
    }
    println("Quota engine checks passed: admission reservations, queued cancellation refund, actual settlement, native administration")
}
