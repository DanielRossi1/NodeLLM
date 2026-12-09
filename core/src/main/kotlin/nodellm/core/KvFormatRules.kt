package nodellm.core

/**
 * Source-verified constraints per KV format (pinned llama.cpp, CPU backend):
 * - quantized V requires flash attention (llama-context.cpp: "quantized V cache requires flash_attn"); the adapter
 *   enables it exactly when V is quantized ([KvFormat.flashRequired]); a quantized K alone keeps unfused attention;
 * - the head width of every layer must be a multiple of the block size, for K and for V (llama-context.cpp block checks);
 * - llama.cpp forces flash attention off only for Grok, which KvShapeReader does not support, so no supported
 *   architecture reaches that path (unknown layouts are refused above for quantized formats only);
 * - every listed format has a CPU vec_dot for K and a to_float for V (ggml-cpu.c type_traits_cpu, ggml.c type_traits).
 */
object KvFormatRules {
    /** Recommendation order: F16 keeps the unquantized path; Q8_0 and then Q4_0 only when RAM or context requires them. */
    val RECOMMENDATION_ORDER = listOf(KvCacheMode.F16, KvCacheMode.Q8_0, KvCacheMode.Q4_0)

    /**
     * Why [format] cannot back [descriptor], or null when the runtime accepts it. Unquantized F16 has no block constraint, so an
     * unknown layout does not block it; quantized formats need a known layout and are refused without one (never a guess).
     */
    fun unsupportedReason(descriptor: ModelDescriptor, format: KvCacheMode): String? {
        if (!format.quantized) return null
        if (descriptor.kvBytes(1, KvCacheMode.F16) == null) return "The KV layout of this model is unknown from its metadata, so no quantized cache format can be verified."
        val widths = listOfNotNull(descriptor.keyDimensions, descriptor.valueDimensions.takeUnless { descriptor.keyOnlyCache },
            descriptor.windowKv?.keyDimensions, descriptor.windowKv?.valueDimensions.takeUnless { descriptor.keyOnlyCache })
        widths.firstOrNull { it % format.blockSize != 0L }?.let {
            return "Head width $it is not a multiple of the ${format.blockSize}-element ${format.name} block."
        }
        return null
    }

    /** Why an asymmetric [format] cannot back [descriptor]: the first reason of its K or V half, or null. */
    fun unsupportedReason(descriptor: ModelDescriptor, format: KvFormat): String? =
        unsupportedReason(descriptor, format.key) ?: unsupportedReason(descriptor, format.value)
}
