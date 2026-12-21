package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private val scopes = setOf("inference:submit", "jobs:read", "jobs:cancel")
private val phone = Identity("master", "native", Role.MASTER, scopes)
private fun until(condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (!condition()) { check(System.nanoTime() < deadline) { "Condition timed out" }; Thread.sleep(5) }
}

/** Generation that holds the slot until released or cancelled; the prompt text tells the call which script to follow. */
private class HoldingBackend : InferenceBackend {
    override val models = listOf(ModelCapabilities("test", true))
    val started = ConcurrentLinkedQueue<String>()
    val stoppedEarly = ConcurrentLinkedQueue<String>()
    val release = ConcurrentLinkedQueue<String>()
    val failAfterText = AtomicBoolean(false)
    override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                          cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
        val label = messages.last().content
        started += label
        if (label.startsWith("text:")) { onText("a"); onText("b"); onText("c") }
        if (label.startsWith("drained")) { onText("p"); throw GenerationPreempted() }
        if (label.startsWith("fail")) { onText("x"); onText("y"); onText("z"); throw IllegalStateException("native fault") }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (label !in release && System.nanoTime() < deadline) {
            if (cancelled()) { stoppedEarly += label; return GenerationOutcome(FinishReason.CANCELLED, 5, 3) }
            Thread.sleep(2)
        }
        return GenerationOutcome(FinishReason.STOP, 4, 2)
    }
    override fun close() {}
}

private fun request(label: String) = GenerationRequest.parse("""{"prompt":"$label","parameters":{"maximumTokens":16}}""".toByteArray())
private fun state(engine: JobEngine, @Suppress("UNUSED_PARAMETER") who: Identity, id: String) = engine.scheduler.adminList(phone, Channel.NATIVE).firstOrNull { it.id == id }?.state

/**
 * Project instructions: the master has absolute priority. A queued master job stops a running client generation at its next token; the client
 * request returns to the queue when it produced nothing, else ends retryable (503 PREEMPTED); a running master job is never preempted.
 * Also: route-internal cancel without the cancel scope, settlement of measured tokens on a mid-generation failure, revoked identity.
 */
fun main() {
    val keys = KeyRegistry()
    val client = keys.authenticate(keys.issue(phone, Channel.NATIVE, "client", setOf("inference:submit")).secret)!!
    val full = keys.authenticate(keys.issue(phone, Channel.NATIVE, "full", scopes).secret)!!
    val settled = ConcurrentLinkedQueue<GenerationOutcome?>()
    val backend = HoldingBackend()
    val engine = JobEngine(PriorityScheduler(QueuePolicy()), backend, { it == phone || keys.active(it) },
        admission = { _, _ -> TokenLease { outcome -> settled += outcome } })
    try {
        // A client generation without output yet goes back to the queue and finishes after the master job.
        val waiting = engine.submit(full, request("wait-client"))
        until { "wait-client" in backend.started }
        val urgent = engine.submit(phone, request("urgent"))
        until { "urgent" in backend.started }
        check("wait-client" in backend.stoppedEarly) { "the client generation was soft-stopped" }
        check(state(engine, full, waiting.id) == JobState.QUEUED) { "it is queued again, not failed: ${state(engine, full, waiting.id)}" }
        check(settled.isEmpty()) { "its token reservation stays open while it waits" }
        backend.release += "urgent"
        until { state(engine, phone, urgent.id) == JobState.COMPLETED }
        until { backend.started.count { it == "wait-client" } == 2 }
        backend.release += "wait-client"
        until { state(engine, full, waiting.id) == JobState.COMPLETED }
        check(engine.result(full, waiting.id)?.get("error") == null) { "no error after the retry" }

        // A client that already produced text cannot be restarted without duplicating it: it fails retryable and settles its tokens.
        settled.clear()
        val partial = engine.submit(full, request("text:partial"))
        until { "text:partial" in backend.started && engine.result(full, partial.id)?.get("output") == "abc" }
        val second = engine.submit(phone, request("urgent2"))
        until { state(engine, full, partial.id) == JobState.FAILED }
        check(engine.result(full, partial.id)?.get("error") == PREEMPTED_MESSAGE) { "retryable message: ${engine.result(full, partial.id)}" }
        until { "urgent2" in backend.started }
        check(settled.single()?.completionTokens == 3) { "the tokens it produced are settled: ${settled.toList()}" }
        backend.release += "urgent2"
        until { state(engine, phone, second.id) == JobState.COMPLETED }

        // A running master job is never preempted by another master job: the second waits its turn.
        val firstMaster = engine.submit(phone, request("m1"))
        until { "m1" in backend.started }
        val secondMaster = engine.submit(phone, request("m2"))
        Thread.sleep(200)
        check("m1" !in backend.stoppedEarly && state(engine, phone, firstMaster.id) == JobState.RUNNING) { "master job untouched" }
        check("m2" !in backend.started) { "the second master job waits for the slot" }
        backend.release += "m1"; backend.release += "m2"
        until { state(engine, phone, secondMaster.id) == JobState.COMPLETED }

        // A client's own request never preempts anything.
        val longClient = engine.submit(full, request("long"))
        until { "long" in backend.started }
        val queuedClient = engine.submit(client, request("queued-client"))
        Thread.sleep(150)
        check("long" !in backend.stoppedEarly) { "client jobs do not preempt" }
        // Route-internal cancel: the key without jobs:cancel cannot cancel through the API but its route can.
        val queued = engine.submit(client, request("never"))
        check(!engine.cancel(client, queued.id)) { "the public cancel needs the scope" }
        check(engine.cancelOwn(client, queued.id)) { "the route's own cancel does not" }
        check(!engine.cancelOwn(full, queued.id)) { "another user's job cannot be cancelled this way" }
        backend.release += "long"; backend.release += "queued-client"
        until { state(engine, full, longClient.id) == JobState.COMPLETED && state(engine, phone, queuedClient.id) == JobState.COMPLETED }

        // Regression: a master speech job runs in the audio lane and never uses the inference slot, so it must not preempt a client generation.
        val spoken = CountDownLatch(1)
        val clientGeneration = engine.submit(full, request("keeps-running"))
        until { "keeps-running" in backend.started }
        val speech = engine.submitNative(phone, Endpoints.AUDIO_SPEECH, NativeWork({ spoken.countDown(); true }))
        check(spoken.await(10, TimeUnit.SECONDS)) { "the master speech job ran beside the generation" }
        Thread.sleep(150)
        check("keeps-running" !in backend.stoppedEarly && state(engine, full, clientGeneration.id) == JobState.RUNNING) { "master speech did not preempt the client generation" }
        // An inference-lane native master job (speech to text) still preempts, as before.
        val transcription = engine.submitNative(phone, Endpoints.AUDIO_TRANSCRIPTIONS, NativeWork({ true }))
        until { "keeps-running" in backend.stoppedEarly }
        until { state(engine, phone, transcription.id) == JobState.COMPLETED }
        until { backend.started.count { it == "keeps-running" } == 2 }
        backend.release += "keeps-running"
        until { state(engine, full, clientGeneration.id) == JobState.COMPLETED && state(engine, phone, speech.id) == JobState.COMPLETED }

        // Regression: a preempted audio job cancelled before its requeue is settled (waiters released), not left unsettled and holding its slot.
        val abandoned = java.util.concurrent.atomic.AtomicInteger()
        lateinit var preemptedWork: NativeWork
        lateinit var preemptedId: String
        val inside = CountDownLatch(1)
        preemptedWork = NativeWork({ cancelled ->
            inside.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!preemptedWork.preempted && System.nanoTime() < deadline) Thread.sleep(2)
            engine.cancelOwn(full, preemptedId) // cancelled between the task returning false and the requeue
            false
        }, { running -> if (!running) abandoned.incrementAndGet() }, restart = {})
        preemptedId = engine.submitNative(full, Endpoints.AUDIO_SPEECH, preemptedWork).id
        check(inside.await(10, TimeUnit.SECONDS))
        val takeover = engine.submitNative(phone, Endpoints.AUDIO_SPEECH, NativeWork({ true }))
        until { state(engine, phone, takeover.id) == JobState.COMPLETED }
        until { abandoned.get() == 1 }
        check(state(engine, full, preemptedId) == JobState.CANCELLED && engine.idle()) { "abandoned preempted job settled and its slot released" }

        // Regression: a lane stopped by the owner's model load/unload is a retryable preemption, not "generation failed" (502).
        val drained = engine.submit(full, request("drained"))
        until { state(engine, full, drained.id) == JobState.FAILED }
        check(engine.result(full, drained.id)?.get("error") == PREEMPTED_MESSAGE) { "retryable message: ${engine.result(full, drained.id)}" }

        // A runtime failure after streamed text settles what was measured, not the whole reservation and not zero.
        settled.clear()
        val broken = engine.submit(full, request("fail"))
        until { state(engine, full, broken.id) == JobState.FAILED }
        until { settled.isNotEmpty() }
        check(settled.single()?.completionTokens == 3) { "measured pieces settle: ${settled.toList()}" }
    } finally { engine.close() }

    // A revoked key is told so (401), not that the runtime is unavailable.
    val revoked = JobEngine(PriorityScheduler(QueuePolicy()), HoldingBackend(), authorized = { false })
    try {
        check(runCatching { revoked.submitNative(client, Endpoints.AUDIO_TRANSCRIPTIONS, NativeWork({ true }, {})) }.exceptionOrNull() is IdentityRevoked)
        check(runCatching { revoked.submit(client, request("x")) }.exceptionOrNull() is IdentityRevoked)
        check(identityRevoked().status == 401 && identityRevoked().body.contains("IDENTITY_REVOKED"))
    } finally { revoked.close() }
    println("Master preemption checks passed: requeue, retryable failure with settled tokens, master never preempted, own cancel, measured settlement, revoked identity")
}
