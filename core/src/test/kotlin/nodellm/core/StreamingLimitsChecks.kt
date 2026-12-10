package nodellm.core

/** Automatic limits with streaming: the native plan's weights need, KV and the margin bound the context. */
fun main() {
    val mib = 1L shl 20
    // Native plan 700 MiB (100 fixed + three 200 MiB blocks), charged with the 1 GiB ring margin: 1724 MiB.
    val layout = StreamLayout(fixedBytes = 100 * mib, largestBlockBytes = 200 * mib, nonExpertBytes = 0, mixture = false)
    val model = ModelDescriptor("llama", "MiniCPM5", "Q4_K_M", listOf("text"), 131072, 1_561_318_368,
        layers = 42, keyDimensions = 128, valueDimensions = 128, kvHeads = 2, streamLayout = layout)
    val charge = StreamLayout.charge(layout)!!
    check(charge == 1724 * mib) { "charge $charge" }
    val free = 2560 * mib
    val streamed = AutomaticLimits.compute(model, KvCacheMode.F16, free, null, streamed = true)
    check(streamed.fits == true && streamed.freeBytes == free) { "$streamed" }
    // The chosen context leaves the charge, its KV and the margin within the free RAM.
    check(model.kvBytes(streamed.contextSize)!! + charge + RuntimeLimits.RUNTIME_MARGIN_BYTES <= free) { "$streamed" }
    // Less free RAM than the minimum context needs (88 MiB KV) plus charge and margin: refused, never guessed.
    val tight = AutomaticLimits.compute(model, KvCacheMode.F16, 1500 * mib, null, streamed = true)
    check(tight.fits == false && tight.contextSize == AutomaticLimits.MINIMUM_CONTEXT) { "$tight" }
    // An unreadable tensor table leaves the streamed limits unknown.
    check(AutomaticLimits.compute(model.copy(streamLayout = null), KvCacheMode.F16, free, null, streamed = true).fits == null)
    println("Streaming limits checks passed: native plan charge, KV and margin bound the automatic context, refusal when short")
}
