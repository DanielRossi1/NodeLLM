package nodellm.gateway

import nodellm.core.*

/** time spent waiting for the person (approval or question) does not consume the run deadline. */
fun main() {
    val identity = Identity("pause-master", "native", Role.MASTER, setOf("inference:submit"))
    val request = GenerationRequest(listOf(ChatMessage("user", "x")), null, GenerationParameters(maximumTokens = 100))
    fun run() = ConversationRun(identity, request, emptyList(), 8, 1_000)
    fun remaining(run: ConversationRun) = run.deadline - System.nanoTime()
    val full = 1_000_000_000L
    // Pausing stops the clock; resuming restores what was left.
    run().let { run ->
        run.deadline = System.nanoTime() + full
        run.pauseForPerson()
        check(run.deadline == Long.MAX_VALUE) { "paused deadline must not expire" }
        Thread.sleep(1_200)
        run.resumeAfterPerson()
        check(remaining(run) in 900_000_000L..full) { "a 1.2 s approval wait must not use the budget: ${remaining(run)}" }
    }
    // Repeated pauses keep the first remainder; a resume without a pause changes nothing.
    run().let { run ->
        run.deadline = System.nanoTime() + full
        run.pauseForPerson(); run.pauseForPerson()
        run.resumeAfterPerson(); run.resumeAfterPerson()
        check(remaining(run) in 900_000_000L..full) { "repeated pause kept the remainder: ${remaining(run)}" }
    }
    // A model wait (deadline unlimited) is not a person wait and stays unlimited after a pause and resume.
    run().let { run ->
        run.deadline = Long.MAX_VALUE
        run.pauseForPerson(); run.resumeAfterPerson()
        check(run.deadline == Long.MAX_VALUE) { "unlimited model wait changed by a person pause" }
    }
    println("Run person-pause checks passed: approval and question waits leave the run budget unchanged")
}
