package nodellm.gateway

import nodellm.core.*

/** Regression (determinism audit F06): the inference worker starts after every field it reads is assigned; a fresh engine accepts work at once. */
fun main() {
    val identity = Identity("master", "native", Role.MASTER, Scopes.user)
    val request = GenerationRequest(listOf(ChatMessage("user", "hello")), "fixture", GenerationParameters(16, 0.0))
    repeat(300) { round ->
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { engine ->
            val failure = runCatching { engine.submit(identity, request) }.exceptionOrNull()
            check(failure is IllegalArgumentException && failure.message == "No matching model loaded") { "round $round: submit must reach the engine, got $failure" }
        }
    }
    println("Job engine start checks passed: 300 fresh engines accept and refuse submissions at once")
}
