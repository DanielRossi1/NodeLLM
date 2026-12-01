package nodellm.core

/**
 * Regression: OLMoE on a 5.2 GB phone showed "Fits with storage streaming" next to "New-load context
 * ceiling: Insufficient free RAM". A resident request that falls back to streaming must use the streamed charge and the
 * free-RAM budget that the streamed verdict uses, so its ceiling and its verdict agree.
 */
fun main() {
    val mib = 1L shl 20
    val layout = StreamLayout(fixedBytes = 100 * mib, largestBlockBytes = 200 * mib, nonExpertBytes = 0, mixture = false)
    val model = ModelDescriptor("llama", "Streamed", "Q4_K_M", listOf("text"), 32768, 3000 * mib,
        layers = 32, keyDimensions = 128, valueDimensions = 128, kvHeads = 8, streamLayout = layout)
    val phoneTotal = 5200 * mib
    // Need when streamed at 2048 tokens: 1212 MiB charge + 256 MiB KV + 512 MiB margin = 1980 MiB, within 2041 MiB free.
    val resident = ModelMemory.estimate(model, 2048, 2041 * mib, true, totalBytes = phoneTotal)
    val streamed = ModelMemory.estimate(model, 2048, 2041 * mib, true, streamed = true)
    check(resident.fit == "FITS_WITH_STREAMING" && !resident.streamed) { resident.fit }
    check(ModelFit.assess(resident)["fit"] == "FITS_WITH_STREAMING")
    check(resident.maximumContextTokens == streamed.maximumContextTokens && (resident.maximumContextTokens ?: 0) >= 2048) {
        "resident ceiling ${resident.maximumContextTokens}, streamed ceiling ${streamed.maximumContextTokens}"
    }
    // Free RAM below the streamed need: refused, and the ceiling says so (0), not a resident budget that the plan cannot use.
    val short = ModelMemory.estimate(model, 2048, 1900 * mib, true, totalBytes = phoneTotal)
    check(short.fit == "INSUFFICIENT" && short.maximumContextTokens == 0) { "${short.fit} ${short.maximumContextTokens}" }
    println("Streaming fallback checks passed: resident fallback ceiling matches the streamed verdict and uses free RAM")
}
