package nodellm.core

private val master = Identity("master", "native-master", Role.MASTER, setOf("inference:submit", "jobs:read", "jobs:cancel"))
private fun caller(id: String) = Identity(id, id, Role.USER, setOf("inference:submit", "jobs:read", "jobs:cancel"))

/** Regression: a finished job's queue time stops at its finish time instead of growing with the wall clock. */
fun main() {
    var time = 1_000L
    val queue = PriorityScheduler(QueuePolicy(clientLevel = { PriorityLevel.NORMAL }), QueueLimits(), { time })
    fun job(id: String) = queue.adminList(master, Channel.NATIVE).single { it.id == id }
    fun elapsed(id: String) = queue.elapsedMillis(job(id))

    val completed = queue.submit(caller("a"), Endpoints.CHAT)            // submitted at 1000
    check(queue.next()?.id == completed.id)
    time = 1_500
    queue.finish(completed.id, success = true)                           // finished at 1500
    check(job(completed.id).finishedAt == 1_500L) { "finish time recorded" }
    time = 9_000
    check(elapsed(completed.id) == 500L) { "completed job stays at 500 ms, was ${elapsed(completed.id)}" }

    val queued = queue.submit(caller("b"), Endpoints.CHAT)               // submitted at 9000
    time = 10_000
    check(elapsed(queued.id) == 1_000L) { "a queued job still counts up to now" }
    check(queue.cancelSubmitted("b", queued.id)) { "cancel" }      // finished at 10000
    check(job(queued.id).state == JobState.CANCELLED && job(queued.id).finishedAt == 10_000L) { "cancelled finish time" }
    time = 20_000
    check(elapsed(queued.id) == 1_000L) { "cancelled job stops at 10000 - 9000, was ${elapsed(queued.id)}" }

    val failed = queue.submit(caller("c"), Endpoints.CHAT)               // submitted at 20000
    time = 21_000
    check(queue.next()?.id == failed.id)
    time = 22_000
    queue.finish(failed.id, success = false)                             // finished at 22000
    time = 99_000
    check(elapsed(failed.id) == 2_000L) { "failed job stops at 22000 - 20000, was ${elapsed(failed.id)}" }

    val expiring = queue.submit(caller("d"), Endpoints.CHAT)             // submitted at 99000
    time = 110_000
    queue.expire(expiring.id)                                            // interrupted at 110000
    time = 500_000
    check(elapsed(expiring.id) == 11_000L) { "interrupted job frozen at 11000 ms, was ${elapsed(expiring.id)}" }
    println("Job elapsed checks passed: finished jobs stop their queue time at the finish instant")
}
