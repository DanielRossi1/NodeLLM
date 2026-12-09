package nodellm.core

private val master = Identity("master", "native-master", Role.MASTER, setOf("inference:submit", "jobs:read", "jobs:cancel"))
private fun user(id: String) = Identity(id, id, Role.USER, setOf("inference:submit", "jobs:read", "jobs:cancel"))

/** Admission with parallel lanes (docs/continuous-batching.md) and the lane plan; one slot keeps the serial node. */
fun main() {
    val levels = mapOf("vip" to PriorityLevel.HIGH, "batch" to PriorityLevel.LOW)
    val policy = QueuePolicy(clientLevel = { levels[it] ?: PriorityLevel.NORMAL })
    var time = 0L

    // Default: one slot, nothing starts beside a running job (master included: it waits for the job end).
    val serial = PriorityScheduler(policy, QueueLimits(8, 4, 10, 16, 2, 5)) { time }
    check(serial.clientSlots == 1)
    val one = serial.submit(user("a"), Endpoints.CHAT); serial.submit(user("b"), Endpoints.CHAT)
    check(serial.next()?.id == one.id && serial.next() == null)
    serial.submit(master, Endpoints.CHAT)
    check(serial.next() == null && serial.runningCount() == 1)

    // Two client lanes: two clients run together, the third waits; the master enters at once beside them.
    val queue = PriorityScheduler(policy, QueueLimits(8, 4, 10, 32, 4, 5)) { time }
    queue.clientSlots = 2
    val low = queue.submit(user("batch"), Endpoints.CHAT)
    val normal = queue.submit(user("a"), Endpoints.CHAT)
    val vip = queue.submit(user("vip"), Endpoints.CHAT)
    check(queue.next()?.id == vip.id && queue.next()?.id == normal.id) // priorities still order the admissions
    check(queue.next() == null) // both client lanes busy; the low client waits
    val phone = queue.submit(master, Endpoints.CHAT)
    check(queue.next()?.id == phone.id && queue.runningCount() == 3) // master lane: never behind clients
    val phoneSecond = queue.submit(master, Endpoints.CHAT)
    check(queue.next() == null) // one master lane: the second master request follows the first (FIFO)
    queue.finish(phone.id, true)
    check(queue.next()?.id == phoneSecond.id)
    // A cancelled client keeps its lane until its worker exits; then the waiting client starts.
    check(queue.cancel(user("vip"), vip.id))
    check(queue.next() == null)
    queue.finish(vip.id, false)
    check(queue.next()?.id == low.id)
    check(runCatching { queue.finish("unknown", true) }.isFailure)

    // Exclusive work (thread sweeps, tokenizer calls) drains the lanes and runs alone; nothing starts beside it.
    val drain = PriorityScheduler(policy, QueueLimits(8, 4, 10, 32, 4, 5)) { time }
    drain.clientSlots = 3
    val running = drain.submit(user("a"), Endpoints.CHAT)
    check(drain.next()?.id == running.id)
    val sweep = drain.submit(master, Endpoints.CHAT)
    val later = drain.submit(user("b"), Endpoints.CHAT)
    val exclusive = { job: Job -> job.id == sweep.id }
    check(drain.next(exclusive = exclusive) == null) // the exclusive master head waits; the client behind it too
    drain.finish(running.id, true)
    check(drain.next(exclusive = exclusive)?.id == sweep.id)
    check(drain.next(exclusive = exclusive) == null) // nothing beside an exclusive job
    drain.finish(sweep.id, true)
    check(drain.next(exclusive = exclusive)?.id == later.id)
    check(runCatching { drain.clientSlots = 0 }.isFailure && runCatching { drain.clientSlots = ParallelSlots.MAXIMUM + 1 }.isFailure)

    // Plan: off for one request, streaming or unknown sizes; lanes shrink, then fewer lanes, to fit a quarter of free RAM.
    val mib = 1L shl 20
    val perToken = 12 * 1024L // e.g. a hybrid model with few attention layers
    val kv = { tokens: Int -> tokens * perToken }
    check(!ParallelSlots.plan(1, 8192, false, 4096 * mib, kv).enabled)
    check(ParallelSlots.plan(4, 8192, true, 4096 * mib, kv).reason!!.contains("storage"))
    check(ParallelSlots.plan(4, 8192, false, null, kv).reason!!.contains("unknown"))
    check(ParallelSlots.plan(4, 8192, false, 4096 * mib) { null }.reason!!.contains("KV size"))
    val full = ParallelSlots.plan(4, 8192, false, 2048 * mib, kv)
    check(full.clients == 4 && full.slotContext == ParallelSlots.MAXIMUM_SLOT_CONTEXT && full.reason == null && full.extraKvBytes == 5 * 4096 * perToken)
    check(ParallelSlots.plan(3, 1500, false, 2048 * mib, kv).slotContext == 1500) // never above the loaded context
    val heavy = { tokens: Int -> tokens * 144 * 1024L } // a 4B transformer: about 144 KiB per token
    // Lanes = clients + 1 (the pinned prefix). 4096 MiB free leaves a 736 MiB budget: 2 lanes of 2048 (864 MiB) do not
    // fit, so the plan stays off; 5120 MiB free leaves 992 MiB and fits two clients at 2048 tokens.
    check(!ParallelSlots.plan(4, 8192, false, 4096 * mib, heavy).enabled)
    val shrunk = ParallelSlots.plan(4, 8192, false, 5120 * mib, heavy)
    check(shrunk.enabled && shrunk.clients == 2 && shrunk.slotContext == 2048)
    check(shrunk.extraKvBytes <= (5120 * mib - heavy(8192)) / 4 && shrunk.reason!!.startsWith("Reduced"))
    check(!ParallelSlots.plan(4, 8192, false, 1400 * mib, heavy).enabled)
    check(runCatching { ParallelSlots.plan(5, 8192, false, 4096 * mib, kv) }.isFailure)
    println("Parallel slot checks passed")
}
