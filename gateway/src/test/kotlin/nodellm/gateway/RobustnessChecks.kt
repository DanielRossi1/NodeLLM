package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.TimeUnit

private val robustMaster = Identity("master", "native", Role.MASTER, setOf("inference:submit", "jobs:read"))

/** Fails with [error] for the first [failures] generations, then answers "ok". */
private class ErrorBackend(private val error: () -> Throwable, private val failures: Int) : InferenceBackend {
    override val models = listOf(ModelCapabilities("test", true))
    private var calls = 0
    override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                          cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
        if (++calls <= failures) throw error()
        onText("ok")
        return GenerationOutcome(FinishReason.STOP)
    }
    override fun close() = Unit
}

private fun waitFor(condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (!condition()) { check(System.nanoTime() < deadline) { "Condition not reached" }; Thread.sleep(5) }
}

/** An OutOfMemoryError or a JNI linkage Error fails one job; the single worker serves the next request. */
fun robustnessChecks() {
    val keys = KeyRegistry()
    val identity = keys.authenticate(keys.issue(robustMaster, Channel.NATIVE, "robust", setOf("inference:submit", "jobs:read")).secret)!!
    for (error in listOf({ OutOfMemoryError("simulated") }, { NoSuchFieldError("simulated") })) {
        val engine = JobEngine(PriorityScheduler(QueuePolicy()), ErrorBackend(error, 1), { it == robustMaster || keys.active(it) })
        try {
            val failed = engine.submit(identity, GenerationRequest.parse("""{"prompt":"a","parameters":{"maximumTokens":8}}""".toByteArray()))
            waitFor { engine.result(identity, failed.id)?.get("state") == JobState.FAILED }
            check(engine.result(identity, failed.id)?.get("error") == "Inference failed unexpectedly. Check the model and free RAM.")
            val next = engine.submit(identity, GenerationRequest.parse("""{"prompt":"b","parameters":{"maximumTokens":8}}""".toByteArray()))
            waitFor { engine.result(identity, next.id)?.get("state") == JobState.COMPLETED }
            check(engine.result(identity, next.id)?.get("output") == "ok")
            // Control tasks: an Error inside the task reports a failed call, and the worker keeps serving.
            check(runCatching { engine.control(robustMaster, Endpoints.CHAT, 2_000) { throw AssertionError("simulated") } }
                .exceptionOrNull() is IllegalStateException)
            check(engine.control(robustMaster, Endpoints.CHAT, 2_000) { 7 } == 7)
        } finally { engine.close() }
    }
    // Reply: NaN and Infinity become null, so every JSON reply stays valid.
    val reply = Reply.json(200, mapOf("x" to Double.NaN, "y" to listOf(Float.POSITIVE_INFINITY, 1.5)))
    check(reply.body == """{"x":null,"y":[null,1.5]}""") { reply.body }
    // SnapshotFields: a failing reader degrades alone; VM-wide failures still propagate.
    val failures = mutableListOf<String>()
    check(SnapshotFields.read(failures, "sensor", 0) { throw NoClassDefFoundError("gone") } == 0 && failures == listOf("sensor: NoClassDefFoundError"))
    check(runCatching { SnapshotFields.read(failures, "memory", 0) { throw OutOfMemoryError("vm") } }.exceptionOrNull() is OutOfMemoryError)
    println("RobustnessChecks passed")
}

fun main() = robustnessChecks()
