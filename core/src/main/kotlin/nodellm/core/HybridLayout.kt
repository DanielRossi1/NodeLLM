package nodellm.core

/** Recurrent layers (no KV, one F32 state per layer) of hybrid models; [UNKNOWN] when the state cannot be determined. */
data class HybridLayout(val recurrentLayers: Long, val stateBytes: Long) {
    companion object {
        val UNKNOWN = HybridLayout(-1, -1)
        /** Architectures whose GGUF may carry recurrent layers, read by [recurrentFlags]. */
        val ARCHITECTURES = setOf("qwen35", "granitehybrid")
        /** Recurrent layer flags per architecture, as llama.cpp sets is_recr_impl; null when the architecture has none. */
        fun recurrentFlags(data: Map<String, Any>, arch: String, layers: Int, kvHeads: List<Long>): List<Boolean>? = when (arch) {
            "qwen35" -> qwen35Flags(data, arch, layers)
            "granitehybrid" -> { require(HybridMetadata.valid(data, arch)); kvHeads.map { it == 0L } } // n_head_kv == 0 marks mamba layers
            else -> null
        }
        /** Mamba-style state per recurrent layer, F32, one sequence (llama.cpp n_embd_r + n_embd_s); UNKNOWN without all ssm keys. */
        fun of(data: Map<String, Any>, arch: String, recurrent: Long): HybridLayout {
            fun positive(key: String): Long? = (data["$arch.$key"] as? Number)?.toLong()?.takeIf { it > 0 }
            val conv = positive("ssm.conv_kernel"); val inner = positive("ssm.inner_size")
            val state = positive("ssm.state_size"); val groups = positive("ssm.group_count")
            if (conv == null || inner == null || state == null || groups == null || !HybridMetadata.valid(data, arch)) return UNKNOWN
            return runCatching {
                val row = Math.addExact(inner, Math.multiplyExact(2L, Math.multiplyExact(groups, state)))
                val perLayer = Math.addExact(Math.multiplyExact(conv - 1, row), Math.multiplyExact(state, inner))
                HybridLayout(recurrent, Math.multiplyExact(Math.multiplyExact(perLayer, 4L), recurrent))
            }.getOrDefault(UNKNOWN)
        }
        private fun qwen35Flags(data: Map<String, Any>, arch: String, layers: Int): List<Boolean> {
            require(HybridMetadata.valid(data, arch))
            require((data["$arch.nextn_predict_layers"] as? Number)?.toLong()?.let { it == 0L } ?: true) { "MTP layers are not modelled" }
            val list = data["$arch.attention.recurrent_layers"]
            if (list is List<*>) { require(list.size == layers); return list.map { it as Boolean } }
            val interval = (data["$arch.full_attention_interval"] as? Number)?.toLong()?.also { require(it > 0) } ?: 4L // llama.cpp default
            return List(layers) { i -> (i + 1L) % interval != 0L } // layer i keeps KV only when (i + 1) % interval == 0
        }
    }
}
