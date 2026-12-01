package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private fun waitFor(condition: () -> Boolean) {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (!condition()) { check(System.nanoTime() < end); Thread.sleep(2) }
}

fun main() {
    val now = AtomicLong(0)
    val entered = CountDownLatch(1); val release = CountDownLatch(1)
    val calls = AtomicInteger(); val cancellations = AtomicInteger(); val settlements = mutableMapOf<String, MutableList<GenerationOutcome?>>()
    val scopes = setOf("inference:submit", "jobs:read", "jobs:cancel")
    val running = Identity("running", "one", Role.USER, scopes)
    val queued = running.copy(userId = "queued", clientId = "two")
    val submitOnly = running.copy(userId = "submit-only", clientId = "three", scopes = setOf("inference:submit"))
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            calls.incrementAndGet(); onText("partial"); entered.countDown()
            while (!cancelled()) Thread.sleep(1)
            cancellations.incrementAndGet()
            check(release.await(5, TimeUnit.SECONDS)) // Deliberately hold the real inference slot after cancellation.
            onText("late text must not append")
            return GenerationOutcome(FinishReason.STOP, 7, 3)
        }
        override fun close() {}
    }
    JobEngine(PriorityScheduler(QueuePolicy()), backend, admission = { identity, _ ->
        TokenLease { result -> synchronized(settlements) { settlements.getOrPut(identity.userId) { mutableListOf() }.add(result) }; Unit }
    }, clock = now::get).use { engine ->
        val request = GenerationRequest.parse("""{"prompt":"fixture"}""".toByteArray())
        val first = engine.submit(running, request, timeoutMillis = 20)
        check(entered.await(5, TimeUnit.SECONDS))
        val second = engine.submit(queued, request, timeoutMillis = 10)
        val third = engine.submit(submitOnly, request, timeoutMillis = 10)
        now.set(10); engine.expire(); engine.expire()
        check(engine.result(queued, second.id)?.get("state") == JobState.INTERRUPTED)
        check(engine.scheduler.live(first.id) && !engine.scheduler.live(third.id))
        synchronized(settlements) {
            check(settlements.keys == setOf("queued", "submit-only"))
            check(settlements.values.all { it.single() == GenerationOutcome(FinishReason.CANCELLED, 0, 0) })
        }
        now.set(20) // Do not call expire: the timer must work with no GET, no polling, no cancel scope.
        waitFor { cancellations.get() == 1 }
        val result = engine.result(running, first.id)!!
        check(result["state"] == JobState.INTERRUPTED && result["deadlineExceeded"] == true)
        check(result["output"] == "partial" && result["error"] == JobDeadline.ERROR && result["remainingMillis"] == 0L)
        check(!engine.idle() && runCatching { engine.reconfigure {} }.isFailure && calls.get() == 1)
        check(!engine.cancel(running, first.id))
        release.countDown(); waitFor { engine.idle() }
        check(engine.result(running, first.id)?.get("state") == JobState.INTERRUPTED)
        check(engine.result(running, first.id)?.get("output") == "partial")
        check(engine.result(running, first.id)?.get("outcome") == GenerationOutcome(FinishReason.CANCELLED, 7, 3))
        synchronized(settlements) { check(settlements.getValue("running").single() == GenerationOutcome(FinishReason.CANCELLED, 7, 3)) }
        now.set(1_000_000); engine.expire()
        check(engine.result(queued, second.id)?.get("timeoutMillis") == 10L && calls.get() == 1)
        check(runCatching { engine.submit(running, request, timeoutMillis = 0) }.isFailure)
        check(runCatching { engine.submit(running, request, timeoutMillis = 600001) }.isFailure)
    }
    val scopeCancellation = CountDownLatch(1)
    val scopeBackend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("scope", true))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            while (!cancelled()) Thread.sleep(1)
            scopeCancellation.countDown(); return GenerationOutcome(FinishReason.CANCELLED, 1, 0)
        }
        override fun close() {}
    }
    JobEngine(PriorityScheduler(QueuePolicy()), scopeBackend).use { engine ->
        val job = engine.submit(submitOnly, GenerationRequest.parse("""{"prompt":"scope"}""".toByteArray()), timeoutMillis = 200)
        check(scopeCancellation.await(5, TimeUnit.SECONDS)); waitFor { engine.idle() }
        check(engine.result(submitOnly, job.id) == null) // Expiry never grants read or cancellation permission.
        check(engine.result(submitOnly.copy(scopes = scopes), job.id)?.get("state") == JobState.INTERRUPTED)
    }
    CompletionFixture().use { fixture ->
        for (value in listOf("0", "600001", "1.5", "\"100\"", "true", "null", "1e100")) {
            val response = fixture.gateway.dispatch("POST", "/api/jobs", "Bearer ${fixture.key.secret}", "application/json",
                """{"prompt":"fixture","timeoutMillis":$value}""".toByteArray())
            check(response.status == 400) { response.body }
        }
        val reply = fixture.gateway.dispatch("POST", "/api/jobs", "Bearer ${fixture.key.secret}", "application/json",
            """{"prompt":"fixture","timeoutMillis":600000}""".toByteArray())
        check(reply.status == 202) { reply.body }
        val id = JsonInput.objectFrom(reply.body.toByteArray()).get("id").asString
        waitFor { fixture.engine.result(fixture.identity, id)?.get("state") == JobState.COMPLETED }
        check(fixture.engine.result(fixture.identity, id)?.get("deadlineExceeded") == false)
    }
    println("Job deadlines passed: unattended expiry, queue refunds, real-slot retention, no replay, scopes, partial text and exact counters")
}
