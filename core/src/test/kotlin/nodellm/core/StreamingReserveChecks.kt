package nodellm.core

/** Streaming reserve = KV of the effective context + compute allowance; unknown KV stays explicit. */
fun main() {
    val RESERVE = RuntimeLimits.RUNTIME_MARGIN_BYTES + MemoryNeed.STREAM_SLACK_BYTES   // compute buffer (legacy flat value: no heads in the metadata) plus the stream slack
    val model = ModelDescriptor("llama", "Tiny", "Q8_0", listOf("text"), 8192, 1_000_000_000,
        layers = 4, keyDimensions = 64, valueDimensions = 64, kvHeads = 2)
    val expectedKv = model.kvBytes(2048, KvCacheMode.F16)!!
    check(StreamingReserve.nativeBytes(model, 2048, KvCacheMode.F16) == expectedKv + RESERVE)
    // Requested context above the trained length is capped: the reserve follows the allocated KV, not the request.
    check(StreamingReserve.nativeBytes(model, 32768, KvCacheMode.F16) == model.kvBytes(8192, KvCacheMode.F16)!! + RESERVE)
    // Quantized KV is smaller than F16 for the same context, so the reserve shrinks with it.
    check(StreamingReserve.nativeBytes(model, 2048, KvCacheMode.Q8_0) < StreamingReserve.nativeBytes(model, 2048, KvCacheMode.F16))
    // Unknown architecture or metadata: no estimate, the native loader must refuse streaming.
    val unknown = ModelDescriptor("unsupported-arch", "X", "Q8_0", listOf("text"), 8192, 1_000_000_000)
    check(StreamingReserve.nativeBytes(unknown, 2048, KvCacheMode.F16) == StreamingReserve.UNKNOWN)
    // Dense model (small enough to keep its weights in the page cache): the KV reserve stops at the working window, whatever the window.
    val dense = ModelDescriptor("llama", "Dense", "Q4_K_M", listOf("text"), 131072, 1_561_318_368, layers = 42, keyDimensions = 128,
        valueDimensions = 128, kvHeads = 2, streamLayout = StreamLayout(369_754_112, 29_937_664, 1_556_172_800, false))
    val working = dense.kvBytes(StreamingReserve.WORKING_WINDOW, KvCacheMode.F16)!! + RESERVE
    check(StreamingReserve.nativeBytes(dense, 31744, KvCacheMode.F16) == working)
    check(StreamingReserve.nativeBytes(dense, 131072, KvCacheMode.F16) == working)
    check(StreamingReserve.nativeBytes(dense, 4096, KvCacheMode.F16) == dense.kvBytes(4096, KvCacheMode.F16)!! + RESERVE)
    // Phone numbers (SM-A528B, 8 Dec): 3347 MiB free after release, native margin 512 MiB; the 1.56 GB model at 31744 now keeps all weights
    // in the page cache (plain mmap, ~8.5 tokens/s) instead of the block ring that gave 1.0 token/s with the full 1302 MiB KV reserved.
    val nativeBudget = (3347L shl 20) - (512L shl 20) - StreamingReserve.nativeBytes(dense, 31744, KvCacheMode.F16)
    check(nativeBudget >= dense.bytes) { "dense 31744 window must leave the weights mapped: budget $nativeBudget < ${dense.bytes}" }
    val fullReserve = dense.kvBytes(31744, KvCacheMode.F16)!! + RESERVE
    check((3347L shl 20) - (512L shl 20) - fullReserve < dense.bytes) { "the old full reserve left too little for the weights" }
    // A mixture keeps the full reserve (its experts are not lazily touched like a dense KV).
    val mixture = dense.copy(streamLayout = StreamLayout(369_754_112, 344_617_600, 904_315_776, true))
    check(StreamingReserve.nativeBytes(mixture, 31744, KvCacheMode.F16) == mixture.kvBytes(31744, KvCacheMode.F16)!! + RESERVE)
    println("Streaming reserve checks passed: KV of the effective context plus compute allowance, unknown stays explicit")
}
