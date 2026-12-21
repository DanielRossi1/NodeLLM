package nodellm.core

private val master = Identity("master", "native-master", Role.MASTER, setOf("inference:submit", "jobs:read", "jobs:cancel"))
private fun caller(id: String) = Identity(id, id, Role.USER, setOf("inference:submit", "jobs:read", "jobs:cancel"))

/** The queue view names the priority level; the raw weight (endpoint + client) and the aging bonus are secondary. */
fun main() {
    check(PriorityLevel.combined(PriorityLevel.LOW.weight * 2) == PriorityLevel.LOW)
    check(PriorityLevel.combined(63) == PriorityLevel.LOW) { "63 is below two NORMAL levels" }
    check(PriorityLevel.combined(100) == PriorityLevel.NORMAL)
    check(PriorityLevel.combined(PriorityLevel.HIGH.weight + PriorityLevel.NORMAL.weight) == PriorityLevel.HIGH)

    var time = 0L
    val queue = PriorityScheduler(QueuePolicy(clientLevel = { PriorityLevel.NORMAL }), QueueLimits(), { time })
    val job = queue.submit(caller("a"), Endpoints.CHAT)
    check(queue.agingBonus(job) == 0L)
    time = 12_000
    check(queue.agingBonus(queue.adminList(master, Channel.NATIVE).single()) == 12_000L / QueueLimits().agingMillis) { "aging counts while queued" }
    check(queue.next()?.id == job.id)
    check(queue.agingBonus(queue.adminList(master, Channel.NATIVE).single()) == 0L) { "a running job no longer ages" }
    println("PriorityLabelChecks passed: combined weight to level, aging bonus only while queued")
}
