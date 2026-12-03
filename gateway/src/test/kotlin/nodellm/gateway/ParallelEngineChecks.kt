package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private val phone = Identity("master", "native-master", Role.MASTER, Scopes.user)
private fun user(id: String) = Identity(id, id, Role.USER, Scopes.user)
private fun until(what: String, condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (!condition()) { check(System.nanoTime() < deadline) { "timed out: $what" }; Thread.sleep(2) }
}

/** Two client lanes: every request blocks in the backend until its prompt text is released. */
private class LaneBackend : InferenceBackend {
    override val models = listOf(ModelCapabilities("lanes", true, contextSize = 4096))
    override val parallelSlots = 2
    val started = ConcurrentHashMap<String, Boolean>() // prompt -> master lane
    val releases = ConcurrentHashMap<String, CountDownLatch>()
    val concurrent = AtomicInteger(); val maximum = AtomicInteger(); val controls = AtomicInteger()
    fun release(prompt: String) = releases.computeIfAbsent(prompt) { CountDownLatch(1) }.countDown()
    override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                          cancelled: () -> Boolean, onText: (String) -> Unit) = error("lanes are used when parallelSlots > 1")
    override fun generateInLane(master: Boolean, model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                                cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
        val prompt = messages.last().content
        maximum.accumulateAndGet(concurrent.incrementAndGet(), ::maxOf)
        try {
            started[prompt] = master
            val latch = releases.computeIfAbsent(prompt) { CountDownLatch(1) }
            while (!latch.await(5, TimeUnit.MILLISECONDS)) if (cancelled()) return GenerationOutcome(FinishReason.CANCELLED, 1, 0)
            onText("answer to $prompt")
            return GenerationOutcome(FinishReason.STOP, 1, 1)
        } finally { concurrent.decrementAndGet() }
    }
    override fun tokenize(model: String, text: String, addSpecial: Boolean): IntArray {
        check(concurrent.get() == 0) { "a control ran beside a lane" }
        controls.incrementAndGet(); return intArrayOf(1)
    }
    override fun close() { check(concurrent.get() == 0) }
}

/** JobEngine with parallel lanes (docs/continuous-batching.md): concurrency, master lane, priorities, cancel, exclusive controls. */
fun main() {
    val backend = LaneBackend()
    val engine = JobEngine(PriorityScheduler(QueuePolicy()), backend)
    fun submit(identity: Identity, prompt: String) = engine.submit(identity, GenerationRequest.parse("""{"prompt":"$prompt"}""".toByteArray()))
    fun state(identity: Identity, job: Job) = engine.result(identity, job.id)!!["state"]
    try {
        val a = submit(user("a"), "a"); val b = submit(user("b"), "b")
        until("two client lanes run together") { backend.started.keys.containsAll(listOf("a", "b")) }
        val c = submit(user("c"), "c")
        Thread.sleep(50)
        check(!backend.started.containsKey("c") && state(user("c"), c) == JobState.QUEUED) { "a third client waits for a lane" }
        val m = submit(phone, "m")
        until("the master enters beside busy client lanes") { backend.started["m"] == true }
        check(backend.started["a"] == false && backend.started["b"] == false)
        backend.release("m")
        until("master done") { state(phone, m) == JobState.COMPLETED }
        check(engine.result(phone, m.id)!!["output"] == "answer to m")
        check(engine.cancel(user("a"), a.id))
        until("a cancelled lane frees its slot for the waiting client") { backend.started.containsKey("c") }
        // An exclusive control waits for the running lanes and runs alone; nothing is admitted beside it.
        val control = Thread { check(engine.control(phone, Endpoints.TOKENS, 5_000) { it.tokenize("lanes", "x", false) }.size == 1) }
        control.start()
        Thread.sleep(50)
        val d = submit(user("d"), "d")
        Thread.sleep(50)
        check(backend.controls.get() == 0 && !backend.started.containsKey("d")) { "the control and later work wait for the lanes" }
        backend.release("b"); backend.release("c")
        control.join(5_000)
        check(!control.isAlive && backend.controls.get() == 1)
        until("work after the control runs") { backend.started.containsKey("d") }
        backend.release("d")
        until("all done") { listOf(b to user("b"), c to user("c"), d to user("d")).all { (job, who) -> state(who, job) == JobState.COMPLETED } }
        check(state(user("a"), a) == JobState.CANCELLED)
        check(backend.maximum.get() == 3) { "two client lanes plus the master lane, never more: ${backend.maximum.get()}" }
    } finally { engine.close() }
    println("Parallel engine checks passed")
}
