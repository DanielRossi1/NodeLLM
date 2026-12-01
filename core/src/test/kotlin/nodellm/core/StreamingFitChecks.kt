package nodellm.core

/** RAM verdicts with storage streaming: the native plan's weights need, KV and the margin, plus the native headroom. */
fun main() {
    val mib = 1L shl 20
    // 32 layers, 8 KV heads, 128-dim F16 K/V: 128 KiB per token; 2048 tokens = 256 MiB.
    // Native plan: 100 MiB fixed tensors and a ring of three 200 MiB blocks (700 MiB), charged with 512 MiB headroom.
    val layout = StreamLayout(fixedBytes = 100 * mib, largestBlockBytes = 200 * mib, nonExpertBytes = 0, mixture = false)
    val model = ModelDescriptor("llama", "Streamed", "Q4_K_M", listOf("text"), 32768, 3000 * mib,
        layers = 32, keyDimensions = 128, valueDimensions = 128, kvHeads = 8, streamLayout = layout)
    // Need when streamed: 1212 MiB charge + 256 MiB KV + 512 MiB margin = 1980 MiB.
    val resident = ModelMemory.estimate(model, 2048, 2000 * mib, true)
    check(resident.fit == "FITS_WITH_STREAMING" && !resident.streamed) { resident.fit }
    check(ModelMemory.estimate(model, 2048, 1900 * mib, true).fit == "INSUFFICIENT")
    check(ModelFit.assess(resident)["fit"] == "FITS_WITH_STREAMING")

    val streamed = ModelMemory.estimate(model, 2048, 2000 * mib, true, streamed = true)
    check(streamed.fit == "FITS_WITH_STREAMING" && streamed.streamed && streamed.estimatedBaseBytes == 1468 * mib) { streamed.toString() }
    check(streamed.assessment()["streamed"] == true && streamed.weightsBytes == 3000 * mib)
    // Largest context whose KV, charge and margin fit in 2000 MiB: 276 MiB left = 2208 tokens, but KV cells are padded to 256,
    // so 2304 (288 MiB) does not fit and the ceiling is 2048.
    val maximum = streamed.maximumContextTokens!!
    fun need(context: Int): Long = model.kvBytes(context)!! + 1212 * mib + RuntimeLimits.RUNTIME_MARGIN_BYTES
    check(need(maximum) <= 2000 * mib && need(maximum + 1) > 2000 * mib) { "ceiling $maximum" }
    check(maximum == 2048) { "ceiling $maximum" }
    check(ModelMemory.estimate(model, 32768, 2000 * mib, true, streamed = true).fit == "INSUFFICIENT")
    check(ModelMemory.estimate(model.copy(streamLayout = null), 2048, 2000 * mib, true, streamed = true).fit == "UNKNOWN")
    // Without KV metadata the streamed verdict stays unknown and the resident verdict stays insufficient.
    check(ModelMemory.estimate(model.copy(architecture = "unknown"), 2048, 2000 * mib, true).fit == "INSUFFICIENT")

    // Canonical use: a 4000 MiB model at 12K context (1536 MiB KV) needs 1212 + 1536 + 512 = 3260 MiB streamed. It does not fit
    // 3500 MiB resident (weights alone exceed it), but the streamed plan fits. 16K (2048 MiB KV) needs 3772 MiB: refused.
    val large = model.copy(bytes = 4000 * mib)
    val wide = ModelMemory.estimate(large, 12288, 3500 * mib, true)
    check(wide.fit == "FITS_WITH_STREAMING" && !ModelFit.canConfigure(wide)) { "$wide" }
    check(ModelFit.canConfigure(ModelMemory.estimate(large, 12288, 3500 * mib, true, streamed = true)))
    check(ModelMemory.estimate(large, 16384, 3500 * mib, true).fit == "INSUFFICIENT")
    check(ModelMemory.estimate(large, 16384, 3700 * mib, true).fit == "INSUFFICIENT")

    // Existing verdicts are unchanged for ordinary models.
    val small = model.copy(bytes = 500 * mib)
    check(ModelMemory.estimate(small, 2048, 4000 * mib, true).fit == "LIKELY_FITS")
    check(ModelMemory.estimate(small, 2048, 4000 * mib, true, streamed = true).fit == "FITS_WITH_STREAMING")
    println("Streaming fit checks passed: streamed need from the native plan, KV ceiling, unknown layout and unchanged verdicts")
}
