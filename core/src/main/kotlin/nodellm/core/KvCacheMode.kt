package nodellm.core

/**
 * KV cache precisions the bundled runtime accepts (llama.cpp pinned in .tools/llama.cpp, CPU backend; see docs/kv-cache.md).
 * [ggmlType] is the ggml_type id handed to the native adapter. Block size and bytes follow ggml's block layout,
 * scales included; unquantized formats have one-element blocks. Only F16 has a measured phone path; the others are
 * source-verified and offered with their own compatibility verdict.
 */
enum class KvCacheMode(val ggmlType: Int, private val blockElements: Long, private val blockBytes: Long) {
    // Declaration order is the offered order: F16 first, then the recommended quantized levels, then the rest.
    F16(1, 1, 2), Q8_0(8, 32, 34), Q4_0(2, 32, 18), Q5_1(7, 32, 24), Q5_0(6, 32, 22), Q4_1(3, 32, 20),
    IQ4_NL(20, 32, 18), BF16(30, 1, 2), F32(0, 1, 4);

    /** Quantized formats need flash attention for V and whole blocks in every head width. */
    val quantized: Boolean get() = blockElements > 1
    val blockSize: Long get() = blockElements

    /** Bytes of one cache row of [width] elements; quantized rows must fill whole blocks. */
    fun rowBytes(width: Long): Long {
        require(width >= 0 && width % blockElements == 0L) { "KV dimensions are incompatible with $name" }
        return Math.multiplyExact(width / blockElements, blockBytes)
    }
}
