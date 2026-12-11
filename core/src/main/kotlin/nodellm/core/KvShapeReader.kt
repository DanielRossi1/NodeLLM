package nodellm.core

/** KV layout of one model as read from its GGUF metadata; the window class is null when no layer uses the window. */
internal data class KvShape(val layers: Long, val full: KvClass, val window: KvClass?, val windowLayers: Long,
                            val windowSize: Long?, val keyOnly: Boolean, val hybrid: HybridLayout?)

/**
 * Metadata-driven KV layout for the architectures whose llama.cpp loader was reviewed (.tools/llama.cpp/src/models).
 * Any missing, inconsistent or unsupported key yields null: an unknown layout is never guessed.
 */
internal object KvShapeReader {
    /** Plain decoders: no KV sharing, no recurrent layers; sliding_window is not read (phi3 disables it, as llama.cpp does).
     *  olmoe (MoE feed-forward, dense attention over every layer, llama-model olmoe graph) keeps the plain layout.
     *  qwen3vl (llama.cpp qwen3vl graph: dense attention with q/k norm on every layer; the vision tower lives in the projector file).
     *  minicpm5_moe (llama.cpp minicpm5-moe graph: gated full attention on every layer, MoE feed-forward) is dense the same way. */
    private val dense = setOf("llama", "qwen2", "qwen2moe", "qwen3", "qwen3moe", "qwen3vl", "olmoe", "minicpm5_moe", "granite", "mistral3", "smollm3", "phi3")
    /** Window period of llama.cpp's load_swa_pattern defaults (dense_first = false); a GGUF pattern key overrides it. */
    private val windowPeriod = mapOf("gemma2" to 2L, "gemma3" to 6L, "cohere2" to 4L)
    /** nanbeige (llama.cpp nanbeige graph): dense attention, num_loops passes over the same weights, each pass with its own KV layers. */
    val SUPPORTED: Set<String> = dense + windowPeriod.keys + setOf("limite", "deepseek2", "qwen35", "granitehybrid", "nanbeige")
    private const val MAX_LAYERS = 4096

    fun read(data: Map<String, Any>, architecture: String?): KvShape? {
        val arch = architecture?.takeIf { it in SUPPORTED } ?: return null
        if ((data["unparsedKeys"] as? Set<*> ?: emptySet<Any>()).any { it is String && it.startsWith("$arch.") }) return null
        return runCatching { Reader(data, arch).shape() }.getOrNull()
    }

    private class Reader(private val data: Map<String, Any>, private val arch: String) {
        private fun raw(suffix: String): Any? = data["$arch.$suffix"]
        private fun number(value: Any?): Long? = (value as? Number)?.toLong()
        private fun positive(suffix: String): Long? = number(raw(suffix))?.also { require(it > 0) }
        /** One value per layer: a scalar applies to all layers, an array has one entry per layer, or per physical block when the
         *  blocks are looped ([loops] passes): llama.cpp copies the block values into every loop (nanbeige.cpp), so they are replicated here. */
        private fun perLayer(suffix: String, layers: Int, loops: Int, allowZero: Boolean): List<Long>? {
            val values = when (val value = raw(suffix)) {
                null -> return null
                is List<*> -> value.map { requireNotNull(number(it)) }.let { list ->
                    if (list.size == layers) list else { require(loops > 1 && list.size * loops == layers); List(loops) { list }.flatten() } }
                else -> List(layers) { requireNotNull(number(value)) }
            }
            require(values.all { if (allowZero) it >= 0 else it > 0 }) { "invalid $suffix" }
            return values
        }

        fun shape(): KvShape {
            val loops = if (arch == "nanbeige") positive("num_loops") ?: 1L else 1L
            val layerCount = Math.multiplyExact(positive("block_count") ?: error("block_count missing"), loops)
            require(layerCount in 1..MAX_LAYERS)
            val layers = layerCount.toInt()
            val headCount = perLayer("attention.head_count", layers, loops.toInt(), allowZero = false)
            val kvHeads = perLayer("attention.head_count_kv", layers, loops.toInt(), allowZero = true) ?: headCount ?: error("head counts missing")
            // llama.cpp defaults: head dimension = embedding / head_count[0]; SWA widths default to the full widths.
            val embedding = positive("embedding_length")
            val defaultDimension = embedding?.let { e -> headCount?.first()?.let { h -> require(e % h == 0L); e / h } }
            val mla = arch == "deepseek2"
            if (mla) require(positive("attention.kv_lora_rank") != null && positive("attention.key_length_mla") != null &&
                positive("attention.value_length_mla") != null) { "MLA keys missing" }
            val keyLength = positive("attention.key_length") ?: defaultDimension ?: error("key length missing")
            val valueLength = positive("attention.value_length") ?: defaultDimension ?: error("value length missing")
            val keyWindow = positive("attention.key_length_swa") ?: keyLength
            val valueWindow = positive("attention.value_length_swa") ?: valueLength
            val recurrent = HybridLayout.recurrentFlags(data, arch, layers, kvHeads) ?: List(layers) { false }
            val windowSize = positive("attention.sliding_window")
            val windowed = windowFlags(layers, windowSize) ?: List(layers) { false }
            var full: KvClass? = null; var window: KvClass? = null; var windowLayers = 0L
            for (i in 0 until layers) {
                if (recurrent[i]) continue
                val isWindow = windowed[i]
                val cls = if (isWindow) KvClass(kvHeads[i], keyWindow, if (mla) null else valueWindow)
                    else KvClass(kvHeads[i], keyLength, if (mla) null else valueLength)
                // A class must be uniform across its layers; otherwise one per-class width would misstate the cache.
                if (isWindow) { window = window?.also { require(it == cls) { "non-uniform window layers" } } ?: cls; windowLayers++ }
                else full = full?.also { require(it == cls) { "non-uniform KV layers" } } ?: cls
            }
            val recurrentCount = recurrent.count { it }.toLong()
            // Zero KV heads on a non-recurrent class is a degenerate header, not a free cache (MLA does not use heads).
            require(mla || recurrentCount > 0 || ((full == null || full.kvHeads > 0) && (window == null || window.kvHeads > 0)))
            return KvShape(layers.toLong(), full ?: KvClass(0, keyLength, if (mla) null else valueLength), window, windowLayers,
                windowSize, mla, if (recurrentCount == 0L) null else HybridLayout.of(data, arch, recurrentCount))
        }

        /** True marks a window layer: llama.cpp sets swa_full off, so these layers keep window + ubatch cells. */
        private fun windowFlags(layers: Int, windowSize: Long?): List<Boolean>? {
            val pattern = raw("attention.sliding_window_pattern")
            fun flags(values: List<*>): List<Boolean> { require(values.size == layers); return values.map { it as Boolean } }
            val period = windowPeriod[arch]
            return when {
                arch == "limite" -> if (windowSize == null || pattern !is List<*>) null else flags(pattern)
                period != null -> when {
                    windowSize == null -> if (arch == "gemma3") null else error("$arch needs sliding_window")
                    pattern is List<*> -> flags(pattern)
                    else -> {
                        val n = number(pattern)?.also { require(it > 0) } ?: period
                        List(layers) { i -> i % n < n - 1 }
                    }
                }
                else -> null
            }
        }
    }
}
