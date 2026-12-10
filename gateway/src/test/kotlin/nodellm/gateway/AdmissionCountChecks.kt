package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A QueueFull from the scheduler returns the key's reservation and is not counted as a request. */
fun main() {
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    val keys = KeyRegistry()
    val issued = keys.issue(master, Channel.NATIVE, "anna", Scopes.user)
    val anna = keys.authenticate(issued.secret)!!
    val release = CountDownLatch(1)
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            while (!release.await(10, TimeUnit.MILLISECONDS) && !cancelled()) { }
            return GenerationOutcome(FinishReason.STOP, 1, 1)
        }
        override fun close() = Unit
    }
    val scheduler = PriorityScheduler(QueuePolicy(), QueueLimits(maximumOutstandingPerUser = 1))
    JobEngine(scheduler, backend, admission = { identity, request -> keys.reserve(identity, request.parameters.maximumTokens) }).use { engine ->
        val request = GenerationRequest(listOf(ChatMessage("user", "hi")), "fixture", GenerationParameters(16))
        engine.submit(anna, request)
        check(runCatching { engine.submit(anna, request) }.exceptionOrNull() is QueueFull)
        val usage = keys.details(master, Channel.NATIVE).single().second
        check(usage.requestCount == 1L && usage.usedTokens == 16L) { "only the admitted request counts: $usage" }
        release.countDown()
    }
    println("Admission count checks passed: QueueFull is not counted")
}
