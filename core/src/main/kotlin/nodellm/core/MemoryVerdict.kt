package nodellm.core

/**
 * Chooses the placement a request is judged under and answers "does it fit" for one context: the single decision behind the
 * verdict, the largest context offered ([ModelMemory]) and the automatic limits ([AutomaticLimits]). A resident request that does
 * not fit is judged streamed (mapped or ring, [MemoryNeed.streamed]) when the streamed load fits; a request already marked streamed
 * is only judged streamed.
 */
internal object MemoryVerdict {
    /** [residentBudget] bounds RESIDENT needs; [streamBudget] (measured free RAM plus credit) bounds every other placement. */
    class Budgets(val residentBudget: Long, val streamBudget: Long)

    fun fits(need: MemoryNeed.Need, budgets: Budgets): Boolean {
        if (need.placement == WeightPlacement.RESIDENT) return need.requiredBytes <= budgets.residentBudget
        return need.requiredBytes <= budgets.streamBudget && MemoryNeed.anonymousFits(need, budgets.streamBudget)
    }

    /** The need judged at [context]; null when the layout is unknown. A need that does not fit is still returned, to show what is missing. */
    fun need(descriptor: ModelDescriptor, context: Int, format: KvFormat, weights: Long, streamed: Boolean, budgets: Budgets): MemoryNeed.Need? {
        val stream = MemoryNeed.streamed(descriptor, context, format, budgets.streamBudget)
        if (streamed) return stream
        val resident = MemoryNeed.resident(descriptor, context, format, weights)
        if (resident != null && fits(resident, budgets)) return resident
        return if (stream != null && fits(stream, budgets)) stream else resident
    }

    fun fits(descriptor: ModelDescriptor, context: Int, format: KvFormat, weights: Long, streamed: Boolean, budgets: Budgets): Boolean =
        need(descriptor, context, format, weights, streamed, budgets)?.let { fits(it, budgets) } == true

    /** Largest value in 0..[ceiling] for which [fits] holds, assuming [fits] is true on a prefix only (the need grows with the context). */
    private fun prefix(ceiling: Int, fits: (Int) -> Boolean): Int {
        var low = 0; var high = ceiling
        while (low < high) { val mid = (low + high + 1) / 2; if (fits(mid)) low = mid else high = mid - 1 }
        return low
    }

    /**
     * Largest context [need] accepts (0 when not even 128 tokens fit). The loader picks mapped, then ring, so the accepted set is the union of
     * three prefixes: resident, mapped (while its page-cache test holds) and ring (only where the mapping is refused); each is searched on its own.
     */
    fun largestContext(descriptor: ModelDescriptor, ceiling: Int, format: KvFormat, weights: Long, resident: Boolean, streamed: Boolean, budgets: Budgets): Int {
        fun ok(need: MemoryNeed.Need?) = need != null && fits(need, budgets)
        val mapped = if (!streamed) 0 else prefix(ceiling) { it >= 128 && ok(MemoryNeed.mapped(descriptor, it, format, budgets.streamBudget)) }
        val ringTop = if (!streamed) 0 else prefix(ceiling) { it >= 128 && ok(MemoryNeed.unmapped(descriptor, it, format)) }
        val ring = if (ringTop >= 128 && MemoryNeed.mapped(descriptor, ringTop, format, budgets.streamBudget) == null) ringTop else 0
        val residentTop = if (!resident) 0 else prefix(ceiling) { it >= 128 && ok(MemoryNeed.resident(descriptor, it, format, weights)) }
        return maxOf(mapped, ring, residentTop)
    }
}
