package nodellm.core

/**
 * K and V cache precisions of one load. K tolerates quantization better than V (K8 is near lossless, V4 is the aggressive
 * half), so the offered formats pair them asymmetrically. Quantized V needs flash attention, which the native adapter enables (see [flashRequired]).
 * [F16] is the default and the only exact format; every other pairing is opt-in with measured quality impact (docs/kv-cache.md).
 * Flash attention follows the same rule in every layer: on when V is quantized, otherwise off (native/flash-attention-policy.hpp).
 */
data class KvFormat(val key: KvCacheMode, val value: KvCacheMode) {
    val symmetric: Boolean get() = key == value
    val quantized: Boolean get() = key.quantized || value.quantized
    /** True when the native adapter must enable flash attention: llama.cpp refuses a quantized V cache without it. */
    val flashRequired: Boolean get() = value.quantized
    /** Short label, e.g. "K8/V4"; symmetric single formats keep the mode name. */
    val label: String get() = PRESETS.entries.firstOrNull { it.value == this }?.key ?: "${key.name}/${value.name}"

    /** Bytes of one token position in one layer, K and V rows of the given widths. */
    fun cellBytes(keyWidth: Long, valueWidth: Long?): Long =
        Math.addExact(key.rowBytes(keyWidth), valueWidth?.let { value.rowBytes(it) } ?: 0L)

    companion object {
        val F16 = KvFormat(KvCacheMode.F16, KvCacheMode.F16)
        val K8V16 = KvFormat(KvCacheMode.Q8_0, KvCacheMode.F16)
        val K8V8 = KvFormat(KvCacheMode.Q8_0, KvCacheMode.Q8_0)
        val K8V4 = KvFormat(KvCacheMode.Q8_0, KvCacheMode.Q4_0)
        val K4V4 = KvFormat(KvCacheMode.Q4_0, KvCacheMode.Q4_0)
        /** Memory-saving ladder, most precise first: K8/V16 before K8/V8 because it avoids the flash-attention prefill penalty. */
        val LADDER = listOf(F16, K8V16, K8V8, K8V4, K4V4)
        val PRESETS: Map<String, KvFormat> = linkedMapOf("F16" to F16, "K8V16" to K8V16, "K8V8" to K8V8, "K8V4" to K8V4, "K4V4" to K4V4)
        fun symmetric(mode: KvCacheMode) = KvFormat(mode, mode)
        /** A saved preset stores K and an optional V mode; null V means the same mode as K (symmetric, as before asymmetric formats). */
        fun of(key: KvCacheMode, value: KvCacheMode?) = KvFormat(key, value ?: key)
        fun parse(name: String): KvFormat? = PRESETS[name.uppercase().replace("/", "")]
    }
}
