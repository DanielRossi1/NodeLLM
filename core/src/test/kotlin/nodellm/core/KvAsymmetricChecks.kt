package nodellm.core

/** Asymmetric K/V formats (opt-in master setting): flash attention follows V, both halves are counted, refusals fall back to F16. */
fun main() {
    val mib = 1L shl 20
    val model = ModelDescriptor("llama", "minicpm5-like", "Q4_K_M", listOf("text"), 32768, 1_000_000L,
        layers = 42, keyDimensions = 128, valueDimensions = 128, kvHeads = 2)
    val k8v16 = KvFormat.of(KvCacheMode.Q8_0, KvCacheMode.F16)
    val k8v8 = KvFormat.of(KvCacheMode.Q8_0, KvCacheMode.Q8_0)
    val k8v4 = KvFormat.of(KvCacheMode.Q8_0, KvCacheMode.Q4_0)

    // Flash attention is decided by the V cache alone (llama.cpp refuses quantized V without it).
    check(!KvFormat.F16.flashRequired && !k8v16.flashRequired) { "F16 V and K8/V16 run unfused attention" }
    check(k8v8.flashRequired && k8v4.flashRequired) { "quantized V requires flash attention" }
    check(KvFormat.of(KvCacheMode.Q8_0, null) == KvFormat.symmetric(KvCacheMode.Q8_0)) { "a missing V mode means symmetric K" }
    check(k8v4.label == "K8V4") { "asymmetric preset label is K8V4" }

    // Both halves are counted: K8/V16 lies between K8/V8 and F16, and the V half alone changes the bytes.
    val f16 = model.kvBytes(4096, KvFormat.F16)!!
    val a = model.kvBytes(4096, k8v16)!!
    val b = model.kvBytes(4096, k8v8)!!
    check(b < a && a < f16) { "K8/V16 ($a) must sit between K8/V8 ($b) and F16 ($f16)" }
    val memory = ModelMemory.estimate(model, 4096, 4096L * mib, true, k8v16, totalBytes = 8192L * mib)
    check(memory.kvBytes == a && memory.kvCache == KvCacheMode.Q8_0 && memory.kvValueCache == KvCacheMode.F16) { "estimate reports both modes" }
    val symmetric = ModelMemory.estimate(model, 4096, 4096L * mib, true, KvCacheMode.Q8_0, totalBytes = 8192L * mib)
    check(symmetric.kvValueCache == null && symmetric.kvBytes == b) { "symmetric estimate keeps the previous meaning" }

    // A refused asymmetric pair falls back to F16 for this load only; the saved pair is not changed by the fallback.
    val odd = model.copy(keyDimensions = 100, valueDimensions = 100)
    val pick = KvFormatFilter.effective(k8v16, odd, 2048, 4096L * mib, 8192L * mib)
    check(pick.format == KvFormat.F16 && pick.reason != null) { "refused asymmetric format falls back to F16 with a reason" }
    val ok = KvFormatFilter.effective(k8v16, model, 2048, 4096L * mib, 8192L * mib)
    check(ok.format == k8v16 && ok.reason == null) { "supported asymmetric format is used as saved" }
    check(KvFormatFilter.effective(KvFormat.F16, model, 2048, 4096L * mib, 8192L * mib).format == KvFormat.F16) { "F16 stays F16" }

    // Presets: no V mode keeps K and V equal; a V mode makes the load asymmetric.
    check(ModelPreset(kvCache = KvCacheMode.Q8_0).kvFormat == KvFormat.symmetric(KvCacheMode.Q8_0)) { "preset without V is symmetric" }
    check(ModelPreset(kvCache = KvCacheMode.Q8_0, kvValueCache = KvCacheMode.Q4_0).kvFormat == k8v4) { "preset V mode is used" }
    println("Asymmetric KV checks passed")
}
