package nodellm.core

/**
 * Compute-buffer estimate against the 16 values measured on the phone (llama.cpp "CPU compute buffer size", F16 KV, CPU, flash off;
 * build/x10/ram-audit): never below a measured value, within a sane factor above it, never below the floor.
 */
fun main() {
    class Point(val name: String, val heads: Long, val embedding: Long, val vocab: Long, val microBatch: Int, val context: Int, val mib: Double)
    val points = listOf(
        Point("SmolLM2-135M", 9, 576, 49152, 256, 2048, 23.76), Point("SmolLM2-135M", 9, 576, 49152, 256, 8192, 83.76),
        Point("Bonsai-2B", 8, 2048, 248320, 256, 2048, 33.01), Point("Bonsai-2B", 8, 2048, 248320, 256, 8192, 87.01),
        Point("Qwen3.5-2B", 8, 2048, 248320, 256, 2048, 33.01), Point("Qwen3.5-2B", 8, 2048, 248320, 256, 8192, 87.01),
        Point("MiniCPM5-2B", 16, 2048, 130560, 256, 2048, 46.51), Point("MiniCPM5-2B", 16, 2048, 130560, 256, 8192, 148.51),
        Point("Qwen3.5-4B", 16, 2560, 248320, 512, 2048, 121.02), Point("Qwen3.5-4B", 16, 2560, 248320, 512, 8192, 325.02),
        Point("Nanbeige4.3-3B", 48, 3072, 166144, 512, 2048, 254.01), Point("Nanbeige4.3-3B", 48, 3072, 166144, 512, 4096, 450.01),
        Point("Qwen3-4B Q8", 32, 2560, 151936, 928, 2048, 320.84), Point("OLMoE", 16, 2048, 50304, 512, 2048, 100.01),
        Point("MiniCPM5-15B", 32, 2048, 130560, 512, 2048, 169.01), Point("MiniCPM5-15B", 32, 2048, 130560, 512, 8192, 565.01))
    for (p in points) {
        val estimate = ComputeBuffer.bytes(p.heads, p.embedding, p.vocab, p.context, p.microBatch)
        val measured = (p.mib * (1 shl 20)).toLong()
        check(estimate >= measured) { "${p.name} ${p.context}: estimate ${estimate shr 20} MiB below measured ${p.mib}" }
        check(estimate <= measured * 2) { "${p.name} ${p.context}: estimate ${estimate shr 20} MiB more than twice the measured ${p.mib}" }
    }
    check(ComputeBuffer.bytes(1, 64, 0, 128, 32) == ComputeBuffer.FLOOR_BYTES) { "floor" }
    // The scores grow with the context and the micro-batch, the base with the micro-batch only.
    check(ComputeBuffer.bytes(8, 2048, 1000, 16384, 256) > ComputeBuffer.bytes(8, 2048, 1000, 8192, 256))
    check(ComputeBuffer.bytes(8, 2048, 1000, 8192, 512) > ComputeBuffer.bytes(8, 2048, 1000, 8192, 256))
    // Descriptors without heads or embedding keep the legacy flat reserve.
    val bare = ModelDescriptor("llama", "Bare", "Q4_0", listOf("text"), 8192, 1L shl 30)
    check(ComputeBuffer.bytes(bare, 8192, WeightPlacement.RESIDENT) == RuntimeLimits.RUNTIME_MARGIN_BYTES)
    // Ring micro-batch mirrors native choose_streamed_ubatch: Qwen3-4B Q8 (E 2560, H 32) at 2048 ran 928 on the phone; the floor is 512, the cap the context.
    check(ComputeBuffer.streamedMicroBatch(2560, 32, 2048, false) == 928)
    check(ComputeBuffer.streamedMicroBatch(3072, 48, 8192, false) == 512 && ComputeBuffer.streamedMicroBatch(2048, 8, 256, false) == 256)
    check(ComputeBuffer.streamedMicroBatch(2048, 8, 65536, true) == 2048 && ComputeBuffer.streamedMicroBatch(0, 8, 2048, false) == 512)
    // Crafted metadata must fail closed: overflow saturates instead of wrapping to the floor or dividing by zero.
    check(ComputeBuffer.bytes(4294967295, 64, 0, 1048576, 512) == Long.MAX_VALUE) { "overflowing scores saturate" }
    check(ComputeBuffer.streamedMicroBatch(2305843009213693952, 8, 2048, true) == 512) { "overflowing per-token falls back to automatic" }
    println("Compute buffer checks passed: ${points.size} measured points covered, floor, growth, fallback and ring micro-batch")
}
