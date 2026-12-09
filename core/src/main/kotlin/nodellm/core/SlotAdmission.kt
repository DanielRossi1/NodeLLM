package nodellm.core

/**
 * Admission of queued jobs to the inference slots (docs/continuous-batching.md). With one client slot nothing starts
 * beside a running job: the behaviour of the single-slot node. With more, the master has a lane of its own that client
 * work never fills, so a master request starts as soon as no other master request runs (it joins the running clients at
 * their next decode step, without waiting for any of them to end), and client jobs start while fewer than
 * [clientSlots] clients run. An exclusive job starts only when nothing runs; while it waits at the head of its lane
 * nothing else starts, so it cannot be starved.
 */
object SlotAdmission {
    fun pick(queued: List<Job>, running: List<Job>, exclusiveRunning: Boolean, clientSlots: Int,
             exclusive: (Job) -> Boolean, best: (List<Job>) -> Job?): Job? {
        if (exclusiveRunning) return null
        val master = queued.filter { it.master }.minByOrNull { it.sequence }
        if (clientSlots <= 1) return if (running.isNotEmpty()) null else master ?: best(queued)
        if (master != null) {
            if (exclusive(master)) return master.takeIf { running.isEmpty() }
            if (running.none { it.master }) return master
        }
        val client = best(queued.filter { !it.master }) ?: return null
        if (exclusive(client)) return client.takeIf { running.isEmpty() }
        return client.takeIf { running.count { !it.master } < clientSlots }
    }
}

/**
 * Plan of the parallel lanes for one load: how many client requests decode together and how many tokens each holds.
 * The master lane keeps the whole loaded context; every client lane adds [slotContext] KV cells, and so does the shared
 * pinned prefix lane (clients + 1 lanes in all), so the extra KV is bounded by [EXTRA_KV_FRACTION] of the RAM left after the weights and the master lane, and by [MAXIMUM_SLOT_CONTEXT] per lane.
 */
data class ParallelPlan(val clients: Int, val slotContext: Int, val extraKvBytes: Long, val reason: String? = null) {
    val enabled: Boolean get() = clients > 1
}

object ParallelSlots {
    const val MAXIMUM = 4
    const val MAXIMUM_SLOT_CONTEXT = 4096
    const val MINIMUM_SLOT_CONTEXT = 2048
    const val EXTRA_KV_FRACTION = 4 // at most a quarter of the available RAM goes to client lanes

    /** [kvBytes] of a lane of n tokens (null: unknown); [available] RAM in bytes (null: unknown). */
    fun plan(requested: Int, contextSize: Int, streaming: Boolean, available: Long?, kvBytes: (Int) -> Long?): ParallelPlan {
        require(requested in 1..MAXIMUM) { "Parallel requests must be between 1 and $MAXIMUM" }
        if (requested == 1) return ParallelPlan(1, 0, 0)
        if (streaming) return ParallelPlan(1, 0, 0, "Parallel requests need the weights in RAM; this model streams them from storage.")
        val free = available ?: return ParallelPlan(1, 0, 0, "Free RAM is unknown, so parallel requests stay off.")
        // Measured after the weights loaded; the master lane's own KV may still be unallocated (F16 contexts are lazy).
        val master = kvBytes(contextSize) ?: return ParallelPlan(1, 0, 0, "The KV size of this model is unknown, so parallel requests stay off.")
        val budget = (free - master).coerceAtLeast(0) / EXTRA_KV_FRACTION
        val context = minOf(contextSize, MAXIMUM_SLOT_CONTEXT)
        for (clients in requested downTo 2) {
            var lane = context
            while (true) {
                val bytes = kvBytes(lane) ?: return ParallelPlan(1, 0, 0, "The KV size of this model is unknown, so parallel requests stay off.")
                val lanes = clients + 1 // the clients and the shared pinned prefix (native/batch-prefix.hpp)
                if (lanes * bytes <= budget) return ParallelPlan(clients, lane, lanes * bytes,
                    if (clients < requested || lane < context) "Reduced to $clients lanes of $lane tokens to fit the free RAM." else null)
                if (lane / 2 < minOf(MINIMUM_SLOT_CONTEXT, context)) break
                lane /= 2
            }
        }
        return ParallelPlan(1, 0, 0, "Not enough free RAM for parallel lanes; requests run one at a time.")
    }
}
