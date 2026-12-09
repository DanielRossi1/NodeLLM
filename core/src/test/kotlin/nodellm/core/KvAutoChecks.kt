package nodellm.core

fun main() {
    val d = ModelDescriptor("llama", "fixture", "Q4_K_M", listOf("text"), 32768, 1_000_000, layers = 4, keyDimensions = 64, valueDimensions = 64, kvHeads = 2)
    // Cell bytes: K+V rows of 128 elements; F16 = 2*256, Q8_0 = 4 blocks*34 = 136, Q4_0 = 4*18 = 72.
    val cells = 1024L * 4
    check(d.kvBytes(1024, KvFormat.F16) == cells * 512)
    check(d.kvBytes(1024, KvFormat.K8V16) == cells * (136 + 256))
    check(d.kvBytes(1024, KvFormat.K8V8) == cells * 272)
    check(d.kvBytes(1024, KvFormat.K8V4) == cells * (136 + 72))
    check(d.kvBytes(1024, KvFormat.K4V4) == cells * 144)
    check(d.kvBytes(1024, KvCacheMode.Q8_0) == d.kvBytes(1024, KvFormat.K8V8))
    val margin = RuntimeLimits.RUNTIME_MARGIN_BYTES
    fun pick(avail: Long) = KvAuto.choose(d, 1024, avail, null)
    fun need(fmt: KvFormat) = d.bytes + d.kvBytes(1024, fmt)!! + margin
    check(pick(8L shl 30).format == KvFormat.F16 && pick(8L shl 30).fits) // default stays F16 whenever it fits
    // With exactly enough RAM for a rung (total unknown: budget = free RAM) the ladder lands on it, in order, never skipping.
    for (format in KvFormat.LADDER) check(pick(need(format)).format == format && pick(need(format)).fits) { "rung ${format.label}" }
    check(pick(need(KvFormat.F16) - 1).format == KvFormat.K8V16)
    check(!pick(1L shl 20).fits && pick(1L shl 20).format == KvFormat.K4V4)
    // Unsupported head width falls to F16 only (quantized blocks need multiples of 32).
    val odd = d.copy(keyDimensions = 31)
    check(KvFormatRules.unsupportedReason(odd, KvFormat.K8V16) != null && KvFormatRules.unsupportedReason(odd, KvFormat.F16) == null)
    check(KvAuto.choose(odd, 1024, 1L shl 20, null).format == KvFormat.F16)
    check(KvFormat.parse("k8/v4") == KvFormat.K8V4 && KvFormat.K8V4.label == "K8V4" && KvFormat.parse("x") == null)
    // Hybrid state is multiplied by (1 + snapshots); the window cache uses the real ubatch.
    val hybrid = d.copy(layers = 4, hybrid = HybridLayout(2, 1000))
    check(hybrid.kvBytes(256, KvFormat.F16, recurrentSnapshots = 0)!! + 3000 == hybrid.kvBytes(256, KvFormat.F16, recurrentSnapshots = 3))
    val window = d.copy(slidingLayers = 3, slidingWindow = 1025)
    // window cells = pad256(window + ubatch): 1536 at ubatch 256, 1792 at 512; one full layer holds 4096 cells; 2 heads * 64 * 2 (K+V) * 2 B = 512 B/cell.
    check(window.kvBytes(4096, KvFormat.F16, microBatch = 256) == (1536L * 3 + 4096) * 512)
    check(window.kvBytes(4096, KvFormat.F16, microBatch = 512) == (1792L * 3 + 4096) * 512)
    println("KvAuto checks passed")
}
