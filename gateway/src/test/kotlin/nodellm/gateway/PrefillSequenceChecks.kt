package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Latches force separate RUNNING updates and an empty terminal update; no timing-based chunk assumption. */
internal fun controlledPrefillChecks() {
    for (stop in listOf<String?>(null, "</think>")) {
        val first = CountDownLatch(1); val next = CountDownLatch(1)
        val second = CountDownLatch(1); val finish = CountDownLatch(1)
        val backend = object : InferenceBackend {
            override val models = listOf(ModelCapabilities("fixture", true, prefilledReasoning = true))
            override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                                  cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
                onText("plan"); first.countDown(); check(next.await(5, TimeUnit.SECONDS))
                onText("</think>Answer"); second.countDown(); check(finish.await(5, TimeUnit.SECONDS))
                return GenerationOutcome(FinishReason.STOP, 7, 3)
            }
            override fun close() { next.countDown(); finish.countDown() }
        }
        val identity = Identity("sequence", "native", Role.MASTER, Scopes.user)
        JobEngine(PriorityScheduler(QueuePolicy()), backend, { true }).use { engine ->
            try {
                val job = engine.submit(identity, GenerationRequest(listOf(ChatMessage("user", "fixture")), "fixture", GenerationParameters()))
                check(first.await(5, TimeUnit.SECONDS))
                var released = 0
                CompletionSession(engine, identity, job.id, "fixture", 5000, { released++ },
                    stop?.let(::listOf) ?: emptyList(), "<think>\n").use { session ->
                    val one = session.next()!!; check(!one.terminal)
                    check(one.text == if (stop == null) "<think>\nplan" else "")
                    next.countDown(); check(second.await(5, TimeUnit.SECONDS))
                    val two = session.next()!!; check(!two.terminal)
                    check(two.text == if (stop == null) "</think>Answer" else "<think>\nplan")
                    finish.countDown()
                    val terminal = session.next()!!
                    check(terminal.terminal && terminal.text.isEmpty())
                    check(terminal.outcome?.reason == FinishReason.STOP)
                    session.close(); session.close(); check(released == 1)
                }
                check(released == 1)
            } finally { next.countDown(); finish.countDown() }
        }
    }
    println("Prefill sequence checks passed: two forced update sequences, prefix once, boundary stop and close once")
}
