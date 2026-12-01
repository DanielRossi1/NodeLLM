package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CompletionFixture(private val pause: Boolean = false, timeout: Long = 5000,
                        private val finish: FinishReason = FinishReason.STOP) : AutoCloseable {
    val master = Identity("test-master", "native", Role.MASTER, emptySet())
    val keys = KeyRegistry()
    val key = keys.issue(master, Channel.NATIVE, "first", setOf("inference:submit", "jobs:read", "jobs:cancel"))
    val identity = keys.authenticate(key.secret)!!
    val entered = CountDownLatch(1)
    val release = CountDownLatch(if (pause) 1 else 0)
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("test", true))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            onText("Ciao è 🚀"); entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            if (!cancelled()) onText(" fine")
            return GenerationOutcome(finish, 12, 5)
        }
        override fun close() {}
    }
    val engine = JobEngine(PriorityScheduler(QueuePolicy()), backend, keys::active)
    val gateway = Gateway(keys, engine, timeout, limiter = RequestRateLimiter.unlimited())
    fun request(body: String, secret: String = key.secret, method: String = "POST", streaming: Boolean = true) =
        gateway.dispatch(method, "/v1/chat/completions", "Bearer $secret", "application/json", body.toByteArray(), streaming)
    override fun close() { release.countDown(); engine.close() }
}
