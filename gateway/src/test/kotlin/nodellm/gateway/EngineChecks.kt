package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private val master = Identity("master", "native", Role.MASTER, emptySet())
private val scopes = setOf("inference:submit", "jobs:read", "jobs:cancel")
private fun await(latch: CountDownLatch) = check(latch.await(5, TimeUnit.SECONDS)) { "Worker timed out" }
private fun until(condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (!condition()) { check(System.nanoTime() < deadline); Thread.sleep(5) }
}

private class ControlledBackend : InferenceBackend {
    override val models = listOf(ModelCapabilities("test", true))
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val calls = AtomicInteger()
    val concurrent = AtomicInteger()
    var maximumConcurrent = 0
    override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                          cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
        maximumConcurrent = maxOf(maximumConcurrent, concurrent.incrementAndGet())
        try {
            calls.incrementAndGet(); entered.countDown(); await(release)
            if (!cancelled()) onText("Risposta è 🚀")
        } finally { concurrent.decrementAndGet() }
        return GenerationOutcome(FinishReason.STOP)
    }
    override fun close() { check(concurrent.get() == 0) }
}

fun main() {
    contextAdmissionChecks()
    rollingQuotaChecks()
    queuedAuthorizationChecks()
    val registry = KeyRegistry()
    val key = registry.issue(master, Channel.NATIVE, "first", scopes)
    val first = registry.authenticate(key.secret)!!
    val otherKey = registry.issue(master, Channel.NATIVE, "second", scopes)
    val second = registry.authenticate(otherKey.secret)!!
    val backend = ControlledBackend()
    val engine = JobEngine(PriorityScheduler(QueuePolicy()), backend, registry::active)
    val request = GenerationRequest.parse("""{"prompt":"Test","parameters":{"maximumTokens":16}}""".toByteArray())
    try {
        val running = engine.submit(first, request)
        await(backend.entered)
        val pending = engine.submit(second, request)
        check(engine.result(second, running.id) == null)
        check(engine.scheduler.cancel(first, running.id))
        check(!engine.idle())
        check(runCatching { engine.reconfigure {} }.isFailure)
        check(backend.calls.get() == 1)
        backend.release.countDown()
        until { engine.result(second, pending.id)?.get("state") == JobState.COMPLETED }
        check(engine.result(first, running.id)?.get("state") == JobState.CANCELLED)
        check(engine.result(second, pending.id)?.get("output") == "Risposta è 🚀")
        check(backend.maximumConcurrent == 1)
    } finally { backend.release.countDown(); engine.close() }

    val revokedBackend = ControlledBackend()
    val revokedEngine = JobEngine(PriorityScheduler(QueuePolicy()), revokedBackend, registry::active)
    try {
        val job = revokedEngine.submit(first, request)
        await(revokedBackend.entered)
        registry.revoke(master, Channel.NATIVE, first.clientId)
        revokedBackend.release.countDown()
        until { revokedEngine.result(first, job.id)?.get("state") == JobState.FAILED }
        check(revokedEngine.result(first, job.id)?.get("output") == "")
        check(runCatching { revokedEngine.submit(first, request) }.isFailure)
    } finally { revokedBackend.release.countDown(); revokedEngine.close() }

    var snapshot = emptyList<KeyRecord>()
    val persisted = KeyRegistry(persist = { snapshot = it })
    val issued = persisted.issue(master, Channel.NATIVE, "saved", scopes)
    val restored = KeyRegistry(snapshot)
    check(restored.authenticate(issued.secret)?.userId?.length == 36)
    check(runCatching { KeyRegistry(snapshot.map { it.copy(identity = it.identity.copy(role = Role.MASTER)) }) }.isFailure)
    val brokenStorage = KeyRegistry(persist = { error("Storage failed") })
    check(runCatching { brokenStorage.issue(master, Channel.NATIVE, "saved", scopes) }.isFailure)
    check(brokenStorage.list(master, Channel.NATIVE).isEmpty())
    println("Engine checks passed: serialized inference, ownership, cancellation, revocation, digest persistence")
}
