package nodellm.core

/** RAM verdicts with storage streaming: the native plan's weights need, KV and the margin, plus the native headroom. */
fun main() {
    val mib = 1L shl 20
    // 32 layers, 8 KV heads, 128-dim F16 K/V: 128 KiB per token; 2048 tokens = 256 MiB.
    // Native plan: 100 MiB fixed tensors and a ring of three 200 MiB blocks (700 MiB), charged with the 1 GiB ring margin.
    val layout = StreamLayout(fixedBytes = 100 * mib, largestBlockBytes = 200 * mib, nonExpertBytes = 0, mixture = false)
    val model = ModelDescriptor("llama", "Streamed", "Q4_K_M", listOf("text"), 32768, 3000 * mib,
        layers = 32, keyDimensions = 128, valueDimensions = 128, kvHeads = 8, streamLayout = layout)
    // Need when streamed: 1724 MiB charge + 256 MiB KV + 512 MiB compute (no heads in the metadata: legacy flat value) = 2492 MiB.
    val resident = ModelMemory.estimate(model, 2048, 2730 * mib, true)
    check(resident.fit == "FITS_WITH_STREAMING" && !resident.streamed) { resident.fit }
    check(ModelMemory.estimate(model, 2048, 2400 * mib, true).fit == "INSUFFICIENT")
    check(ModelFit.assess(resident)["fit"] == "FITS_WITH_STREAMING")

    val streamed = ModelMemory.estimate(model, 2048, 2730 * mib, true, streamed = true)
    check(streamed.fit == "FITS_WITH_STREAMING" && streamed.streamed && streamed.estimatedBaseBytes == 2108 * mib) { streamed.toString() }
    check(streamed.assessment()["streamed"] == true && streamed.weightsBytes == 3000 * mib)
    // Largest context whose KV, charge and compute fit in 2730 MiB less the 128 MiB stream slack: 366 MiB left = 2912 tokens, KV cells are padded to 256: ceiling 2816.
    val maximum = streamed.maximumContextTokens!!
    fun need(context: Int): Long = model.kvBytes(context)!! + 1724 * mib + RuntimeLimits.RUNTIME_MARGIN_BYTES
    check(need(maximum) <= 2602 * mib && need(maximum + 1) > 2602 * mib) { "ceiling $maximum" }
    check(maximum == 2816) { "ceiling $maximum" }
    check(ModelMemory.estimate(model, 32768, 2730 * mib, true, streamed = true).fit == "INSUFFICIENT")
    check(ModelMemory.estimate(model.copy(streamLayout = null), 2048, 2730 * mib, true, streamed = true).fit == "UNKNOWN")
    // Without KV metadata the streamed verdict stays unknown and the resident verdict stays insufficient.
    check(ModelMemory.estimate(model.copy(architecture = "unknown"), 2048, 2730 * mib, true).fit == "INSUFFICIENT")

    // Canonical use: a 4000 MiB model at 12K context (1536 MiB KV) needs 1724 + 1536 + 512 = 3772 MiB streamed. It does not fit
    // 3500 MiB resident (weights alone exceed it), but the streamed plan fits. 16K (2048 MiB KV) needs 4284 MiB: refused.
    val large = model.copy(bytes = 4000 * mib)
    val wide = ModelMemory.estimate(large, 12288, 4000 * mib, true)
    check(wide.fit == "FITS_WITH_STREAMING" && !ModelFit.canConfigure(wide)) { "$wide" }
    check(ModelFit.canConfigure(ModelMemory.estimate(large, 12288, 4000 * mib, true, streamed = true)))
    check(ModelMemory.estimate(large, 16384, 3900 * mib, true).fit == "INSUFFICIENT")
    check(ModelMemory.estimate(large, 16384, 4000 * mib, true).fit == "INSUFFICIENT")

    // Existing verdicts are unchanged for ordinary models.
    val small = model.copy(bytes = 500 * mib)
    check(ModelMemory.estimate(small, 2048, 4000 * mib, true).fit == "LIKELY_FITS")
    check(ModelMemory.estimate(small, 2048, 4000 * mib, true, streamed = true).fit == "FITS_WITH_STREAMING")
    println("Streaming fit checks passed: streamed need from the native plan, KV ceiling, unknown layout and unchanged verdicts")
}
