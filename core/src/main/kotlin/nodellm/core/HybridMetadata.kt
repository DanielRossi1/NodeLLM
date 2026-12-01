package nodellm.core

/** Refuse partial or coerced metadata before combining dimensions into an estimate. */
internal object HybridMetadata {
    private val scalarKeys = listOf("block_count", "embedding_length", "context_length", "attention.head_count",
        "attention.head_count_kv", "attention.key_length", "attention.value_length", "full_attention_interval",
        "nextn_predict_layers", "ssm.conv_kernel", "ssm.inner_size", "ssm.state_size", "ssm.group_count")

    private val perLayerKeys = setOf("attention.head_count", "attention.head_count_kv")

    private val positiveKeys = setOf("block_count", "embedding_length", "context_length", "attention.head_count",
        "attention.head_count_kv", "attention.key_length", "attention.value_length")

    fun valid(data: Map<String, Any>, architecture: String): Boolean {
        val wire = data["wireTypes"] as? Map<*, *> ?: return false
        val unparsed = data["unparsedKeys"] as? Set<*> ?: emptySet<Any>()
        for (suffix in scalarKeys) {
            val key = "$architecture.$suffix"
            if (key !in data && key !in wire && key !in unparsed) continue
            val value = data[key]
            // Per-layer head counts may be arrays (wire type 9); llama.cpp then reads one value per layer.
            if (suffix in perLayerKeys && value is List<*>) {
                if (key in unparsed || wire[key] != 9 || value.any { it !is Long || it !in 0..0xffffffffL }) return false
                continue
            }
            if (key in unparsed || wire[key] != 4 || value !is Long || value !in 0..0xffffffffL) return false
            if (suffix in positiveKeys && value == 0L) return false
        }
        // This layout has no verified sliding-window variant. Do not subtract cells from a guessed layer set.
        return listOf("attention.sliding_window", "attention.sliding_window_pattern").none {
            val key = "$architecture.$it"
            key in data || key in wire || key in unparsed
        }
    }
}
