package nodellm.core

/** The resident budget: the smaller of a share of total RAM and free RAM plus the reclaim allowance; streamed loads keep free RAM. */
fun main() {
    val mib = 1L shl 20
    val phoneTotal = 5_200_000_000L
    val minicpm = ModelDescriptor("llama", "MiniCPM5", "Q4_K_M", listOf("text"), 131072, 1_561_318_368,
        layers = 42, keyDimensions = 128, valueDimensions = 128, kvHeads = 2)
    check(ResidentBudget.bytes(1_916_092L * 1024, phoneTotal) == (phoneTotal * ResidentBudget.RESIDENT_TOTAL_FRACTION).toLong())
    // Free RAM above the share never raises the budget: the share is the ceiling (5.2 GB total gives 2.6 GB).
    check(ResidentBudget.bytes(4096 * mib, phoneTotal) == (phoneTotal * ResidentBudget.RESIDENT_TOTAL_FRACTION).toLong()) { "share is a ceiling" }
    // Low free RAM gets the reclaim allowance on top, but never above the share.
    check(ResidentBudget.bytes(300 * mib, phoneTotal) == 300 * mib + ResidentBudget.RECLAIM_ALLOWANCE_BYTES) { "reclaim allowance" }
    // OLMoE-sized weights (3.67 GiB) never fit the bounded budget on a 5.2 GB phone, whatever the free RAM.
    check(ResidentBudget.bytes(1_916_092L * 1024, phoneTotal) < 3_940_000_000L) { "OLMoE resident budget" }
    check(ResidentBudget.bytes(1000, null) == 1000L) { "unknown total keeps the measured free RAM" }
    // The UI verdict and the planner read the same budget: MiniCPM5 at 1.9 GB free is LIKELY_FITS with the total, INSUFFICIENT without it.
    val withTotal = ModelMemory.estimate(minicpm, 2048, 1_916_092L * 1024, true, KvCacheMode.F16, totalBytes = phoneTotal)
    check(withTotal.fit == "LIKELY_FITS" && withTotal.ramBudgetBytes == ResidentBudget.bytes(1_916_092L * 1024, phoneTotal)) { "${withTotal.fit}" }
    check(ModelMemory.estimate(minicpm, 2048, 1_916_092L * 1024, true, KvCacheMode.F16).fit == "INSUFFICIENT")
    // Streamed verdicts never use the resident share: the measured free RAM bounds them.
    val streamed = ModelMemory.estimate(minicpm, 2048, 300 * mib, true, KvCacheMode.F16, streamed = true, totalBytes = phoneTotal)
    check(streamed.ramBudgetBytes == 300 * mib && streamed.totalRamBytes == null) { "$streamed" }
    // Free RAM above the share: the measured value is the budget.
    check(ModelMemory.estimate(minicpm, 2048, 4096 * mib, true, totalBytes = phoneTotal).ramBudgetBytes == ResidentBudget.bytes(4096 * mib, phoneTotal))
    println("Resident budget checks passed: min(total share, free RAM + reclaim allowance), streamed verdicts keep the measured RAM")
}
