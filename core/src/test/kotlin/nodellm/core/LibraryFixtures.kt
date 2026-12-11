package nodellm.core

/** Header values of the phone's library models (SM-A528B, see docs/automatic-limits.md); the KV shape of the hybrid Qwen3.5 is stood in by dense layers. */
object LibraryFixtures {
    const val MIB = 1L shl 20
    const val TOTAL = 5_619_449_856L
    private fun model(name: String, arch: String, bytes: Long, layers: Long, kvHeads: Long, dim: Long, ctx: Long, heads: Long, emb: Long, vocab: Long, layout: StreamLayout) =
        ModelDescriptor(arch, name, "Q4_K_M", listOf("text"), ctx, bytes, layers = layers, keyDimensions = dim, valueDimensions = dim, kvHeads = kvHeads, streamLayout = layout,
            embeddingLength = emb, attentionHeads = heads, vocabularySize = vocab)
    val q35b4 = model("Qwen3.5-4B", "qwen3", 2_793_675_360, 32, 4, 128, 262144, 16, 2560, 248320, StreamLayout(521482240, 73747200, 2729969664, false, 2729969664))
    val q35b2 = model("Qwen3.5-2B", "qwen3", 1_280_835_840, 24, 2, 256, 262144, 8, 2048, 248320, StreamLayout(417185792, 38556288, 1269873920, false, 1269873920))
    val minicpm2 = model("MiniCPM5-2B", "llama", 1_561_318_368, 42, 2, 128, 131072, 16, 2048, 130560, StreamLayout(369754112, 29937664, 1556172800, false, 1556172800))
    val minicpm15 = model("MiniCPM5-15B", "minicpm5_moe", 9_115_883_936, 28, 2, 128, 524288, 32, 2048, 130560, StreamLayout(369754112, 344617600, 904315776, true, 9110733696))
    val nanbeige = model("Nanbeige4.3-3B", "nanbeige", 2_793_675_360, 44, 8, 128, 524288, 48, 3072, 166144, StreamLayout(2789707776, 0, 2789707776, false, 2789707776, true))
    val qwen3q8 = model("Qwen3-4B Q8", "qwen3", 4_280_405_792, 36, 8, 128, 40960, 32, 2560, 151936, StreamLayout(413276160, 107254784, 4274448384, false, 4274448384))
    val qwen3vl = model("Qwen3-VL-2B", "qwen3vl", 1_107_409_952, 28, 8, 128, 262144, 16, 2048, 151936, StreamLayout(255260672, 32113664, 1101457408, false, 1101457408))
    val all = listOf(q35b4, q35b2, minicpm2, minicpm15, nanbeige, qwen3q8, qwen3vl)
}
