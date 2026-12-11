package nodellm.core

/**
 * RAM a resident load may plan against. MemAvailable understates what the foreground app can get on Android, because
 * the low-memory killer reclaims cached background apps, so a resident plan may count [RECLAIM_ALLOWANCE_BYTES] above the
 * measured free RAM. It may never exceed [RESIDENT_TOTAL_FRACTION] of total RAM: the earlier rule (the larger of the two)
 * let a 3.67 GiB OLMoE load run resident on a 5.2 GB phone and get the app killed.
 * [creditBytes] (what an engine about to be released frees) joins the free RAM BEFORE the cap: after the release the measured free RAM
 * already contains it, so a preview that capped first and added the credit later offered windows Load then refused.
 * Callers still add [RuntimeLimits.RUNTIME_MARGIN_BYTES] to each requirement. Streamed loads never use this budget.
 */
object ResidentBudget {
    /** Share of total RAM a resident load may plan against (start value, see docs/automatic-limits.md). */
    const val RESIDENT_TOTAL_FRACTION = 0.5
    /** Memory the system may still reclaim from cached apps beyond the measured free RAM (docs/automatic-limits.md). */
    const val RECLAIM_ALLOWANCE_BYTES = 1L shl 30

    /** Free RAM for a resident verdict: the smaller of the share of total RAM and free RAM plus the reclaim allowance.
     *  A null [totalBytes] (unknown total) keeps only the measured free RAM, without any allowance. */
    fun bytes(availableBytes: Long, totalBytes: Long?, creditBytes: Long = 0L): Long {
        require(availableBytes >= 0 && creditBytes >= 0 && (totalBytes == null || totalBytes >= 0)) { "RAM sizes must not be negative" }
        val free = runCatching { Math.addExact(availableBytes, creditBytes) }.getOrDefault(Long.MAX_VALUE / 2)
        if (totalBytes == null) return free
        val share = (totalBytes * RESIDENT_TOTAL_FRACTION).toLong()
        return minOf(share, free + RECLAIM_ALLOWANCE_BYTES)
    }
}
