package nodellm.core

/** Streaming reserve = KV of the effective context + compute allowance; unknown KV stays explicit. */
fun main() {
    val model = ModelDescriptor("llama", "Tiny", "Q8_0", listOf("text"), 8192, 1_000_000_000,
        layers = 4, keyDimensions = 64, valueDimensions = 64, kvHeads = 2)
    val expectedKv = model.kvBytes(2048, KvCacheMode.F16)!!
    check(StreamingReserve.nativeBytes(model, 2048, KvCacheMode.F16) == expectedKv + RuntimeLimits.RUNTIME_MARGIN_BYTES)
    // Requested context above the trained length is capped: the reserve follows the allocated KV, not the request.
    check(StreamingReserve.nativeBytes(model, 32768, KvCacheMode.F16) == model.kvBytes(8192, KvCacheMode.F16)!! + RuntimeLimits.RUNTIME_MARGIN_BYTES)
    // Quantized KV is smaller than F16 for the same context, so the reserve shrinks with it.
    check(StreamingReserve.nativeBytes(model, 2048, KvCacheMode.Q8_0) < StreamingReserve.nativeBytes(model, 2048, KvCacheMode.F16))
    // Unknown architecture or metadata: no estimate, the native loader must refuse streaming.
    val unknown = ModelDescriptor("unsupported-arch", "X", "Q8_0", listOf("text"), 8192, 1_000_000_000)
    check(StreamingReserve.nativeBytes(unknown, 2048, KvCacheMode.F16) == StreamingReserve.UNKNOWN)
    println("Streaming reserve checks passed: KV of the effective context plus compute allowance, unknown stays explicit")
}
