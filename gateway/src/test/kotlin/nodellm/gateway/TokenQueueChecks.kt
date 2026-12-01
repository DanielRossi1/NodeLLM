package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Tokenizer calls share the single inference slot with generation: they never overlap it, and they time out cleanly. */
fun main() {
    val master = Identity("test-master", "native", Role.MASTER, emptySet())
    val keys = KeyRegistry()
    val client = keys.authenticate(keys.issue(master, Channel.NATIVE, "queue", Scopes.user).secret)!!
    val release = CountDownLatch(1)
    val entered = CountDownLatch(1)
    val events = java.util.concurrent.CopyOnWriteArrayList<String>()
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            events.add("generate-start"); entered.countDown()
            check(release.await(5, TimeUnit.SECONDS)); events.add("generate-end")
            return GenerationOutcome(FinishReason.STOP, 1, 1)
        }
        override fun tokenize(model: String, text: String, addSpecial: Boolean): IntArray { events.add("tokenize"); return intArrayOf(7) }
        override fun close() = Unit
    }
    val engine = JobEngine(PriorityScheduler(QueuePolicy()), backend, keys::active)
    val pool = Executors.newSingleThreadExecutor()
    engine.submit(client, GenerationRequest.parse("""{"messages":[{"role":"user","content":"hi"}]}""".toByteArray()))
    check(entered.await(5, TimeUnit.SECONDS))
    val pending = pool.submit<IntArray> { engine.control(client, Endpoints.TOKENS, 5_000) { it.tokenize("fixture", "x", true) } }
    Thread.sleep(150)
    check(!pending.isDone) { "tokenizer must wait while generation holds the slot" }
    release.countDown()
    check(pending.get(5, TimeUnit.SECONDS).toList() == listOf(7)) { "tokenizer result is returned" }
    check(events == listOf("generate-start", "generate-end", "tokenize")) { "order: $events" }

    // A held slot makes a short wait time out, and the expired call never runs later.
    val blocked = CountDownLatch(1)
    val slow = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            entered.countDown(); check(blocked.await(5, TimeUnit.SECONDS)); return GenerationOutcome(FinishReason.STOP, 1, 1)
        }
        override fun tokenize(model: String, text: String, addSpecial: Boolean): IntArray { events.add("late"); return intArrayOf(1) }
        override fun close() = Unit
    }
    val second = JobEngine(PriorityScheduler(QueuePolicy()), slow, keys::active)
    second.submit(client, GenerationRequest.parse("""{"messages":[{"role":"user","content":"hi"}]}""".toByteArray()))
    val timedOut = runCatching { second.control(client, Endpoints.TOKENS, 50) { it.tokenize("fixture", "x", true) } }.exceptionOrNull()
    check(timedOut is IllegalStateException && timedOut.message!!.contains("did not answer")) { "timeout is reported: $timedOut" }
    blocked.countDown()
    Thread.sleep(200)
    check(!events.contains("late")) { "an expired tokenizer call must not run" }
    second.close(); engine.close(); pool.shutdownNow()
    println("token queue checks passed")
}
