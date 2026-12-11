package nodellm.core

private val phone = Identity("master", "native-master", Role.MASTER, setOf("inference:submit", "jobs:read", "jobs:cancel"))
private fun client(id: String) = Identity(id, id, Role.USER, setOf("inference:submit", "jobs:read", "jobs:cancel"))

/** Master lane: always first, FIFO, own bounded capacity, never preempts a running job. */
fun main() {
    val levels = mutableMapOf("vip" to PriorityLevel.HIGH, "batch" to PriorityLevel.LOW)
    val policy = QueuePolicy(clientLevel = { levels[it] ?: PriorityLevel.NORMAL })
    policy.configure(phone, Channel.NATIVE, Endpoints.CHAT, PriorityLevel.HIGH)
    var time = 0L
    val queue = PriorityScheduler(policy, QueueLimits(2, 1, 10, 8, 2, 50)) { time }
    val running = queue.submit(client("batch"), Endpoints.CHAT)
    check(queue.next()?.id == running.id)
    val vip = queue.submit(client("vip"), Endpoints.CHAT)
    queue.submit(client("other"), Endpoints.CHAT)
    check(runCatching { queue.submit(client("late"), Endpoints.CHAT) }.exceptionOrNull() is QueueFull)
    time = 1_000_000 // Client aging is capped: it can never reach the master lane.
    val firstMaster = queue.submit(phone, Endpoints.CHAT_COMPLETIONS)
    val secondMaster = queue.submit(phone, Endpoints.CHAT)
    check(queue.adminList(phone,Channel.NATIVE).map { it.id }.take(3) == listOf(running.id,firstMaster.id,secondMaster.id))
    check(firstMaster.master && !vip.master)
    // Master is outside client global and per-user limits, but has its own cap.
    check(runCatching { queue.submit(phone, Endpoints.CHAT) }.exceptionOrNull() is QueueFull)
    check(queue.next() == null) // No preemption: the running client keeps the slot.
    queue.finish(running.id, true)
    check(queue.next()?.id == firstMaster.id)
    queue.finish(firstMaster.id, true)
    check(queue.next()?.id == secondMaster.id) // FIFO inside the master lane.
    queue.finish(secondMaster.id, true)
    check(queue.next()?.id == vip.id)
    queue.finish(vip.id, true)

    val levelsQueue = PriorityScheduler(policy, QueueLimits(8, 4, 10, 16, 2, 5)) { time }
    time = 0
    val low = levelsQueue.submit(client("batch"), Endpoints.CHAT)
    time = 1_000
    val high = levelsQueue.submit(client("vip"), Endpoints.CHAT)
    check(levelsQueue.next()?.id == high.id) // Cap 5 < level gap 50: no overtaking.
    levelsQueue.finish(high.id, true)
    levels["batch"] = PriorityLevel.HIGH // Key level changes apply to queued work.
    val normal = levelsQueue.submit(client("other"), Endpoints.CHAT)
    check(levelsQueue.next()?.id == low.id)
    levelsQueue.finish(low.id, true)
    check(levelsQueue.next()?.id == normal.id)

    // Default aging: a LOW job waiting 550 s reaches the bonus cap and overtakes a fresh HIGH+HIGH arrival before any deadline.
    val defaults = PriorityScheduler(QueuePolicy(clientLevel = { if (it == "batch") PriorityLevel.LOW else PriorityLevel.HIGH }), QueueLimits()) { time }
    time = 0
    val agedLow = defaults.submit(client("batch"), Endpoints.CHAT)
    time = 550_000
    val freshHigh = defaults.submit(client("vip2"), Endpoints.CHAT)
    check(defaults.next()?.id == agedLow.id) { "aged low overtakes fresh high with default limits" }
    defaults.finish(agedLow.id, true)

    check(PriorityLevel.legacyClient(0) == PriorityLevel.NORMAL && PriorityLevel.legacyClient(5) == PriorityLevel.LOW)
    check(PriorityLevel.legacyClient(30) == PriorityLevel.HIGH && PriorityLevel.legacyClient(75) == PriorityLevel.HIGH)
    check(PriorityLevel.legacyEndpoint(50) == PriorityLevel.NORMAL && PriorityLevel.legacyEndpoint(0) == PriorityLevel.LOW)
    val legacy = KeyRegistry(listOf(KeyRecord(client("x").copy(clientId = java.util.UUID.randomUUID().toString()),
        "0".repeat(64), ClientSettings(priority = 50).copy(priority = 30))))
    check(legacy.details(phone, Channel.NATIVE).single().second.priority == PriorityLevel.HIGH.weight)
    check(runCatching { ClientSettings(priority = 40).validate() }.isFailure)
    println("Queue checks passed: master lane first/FIFO/bounded, no preemption, capped client aging, live key levels, legacy migration")
}
