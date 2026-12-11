package nodellm.core

/**
 * Metadata-driven KV estimate per architecture. Expected values are computed by hand from the llama.cpp allocation rules:
 * - llama-kv-cache.cpp: K and V tensors are [n_embd_k_gqa(il) x kv_size] per layer, kv_size = n_ctx padded to 256;
 *   n_embd_k_gqa = n_embd_head_k * n_head_kv(il); MLA (deepseek2) has no V tensor (has_v = !is_mla).
 * - llama-kv-cache-iswa.cpp: size_swa = PAD(min(kv_size, n_swa + n_ubatch), 256) when swa_full is off. n_ubatch =
 *   min(n_batch, 512) (llama-context.cpp:334): 512 when streaming; the non-streaming native setting (n_batch 256) is
 *   smaller, so the 512 used here is an upper bound of at most 256 cells per window layer.
 * - llama-memory-recurrent.cpp: recurrent rows are n_embd_r + n_embd_s per recurrent layer, F32, one sequence.
 */
fun main() {
    val f16 = KvCacheMode.F16; val q8 = KvCacheMode.Q8_0; val q4 = KvCacheMode.Q4_0
    fun meta(arch: String, vararg entries: Pair<String, Any>): Map<String, Any> {
        val data = linkedMapOf<String, Any>("general.architecture" to arch, "general.file_type" to 15)
        entries.forEach { (key, value) -> data["$arch.$key"] = value }
        data["wireTypes"] = data.filterKeys { it.startsWith("$arch.") }.mapValues { if (it.value is List<*>) 9 else 4 }
        return data
    }
    fun model(arch: String, vararg entries: Pair<String, Any>) = ModelDescriptor.fromMetadata(meta(arch, *entries), 1L)
    fun kv(descriptor: ModelDescriptor, context: Int, cache: KvCacheMode = f16) = descriptor.kvBytes(context, cache)

    // llama, dense MHA-like GQA (32 layers, 8 kv heads of 128): K+V per layer = 2 * 1024 * 2 bytes * cells.
    val llama = model("llama", "block_count" to 32L, "embedding_length" to 4096L, "attention.head_count" to 32L, "attention.head_count_kv" to 8L)
    check(kv(llama, 4096) == 536_870_912L) { "F16 llama: 32 * 4096 * (1024*2 + 1024*2)" }
    check(kv(llama, 4096, q8) == 285_212_672L) { "Q8_0 rows: 1024/32 blocks * 34 bytes" }
    check(kv(llama, 1000) == kv(llama, 1024)) { "cells round up to 256" }

    // qwen2 GQA: head dim from embedding/heads (1536/12 = 128), 2 kv heads; Q4_0 rows of 256 elements = 8 blocks * 18.
    val qwen2 = model("qwen2", "block_count" to 28L, "embedding_length" to 1536L, "attention.head_count" to 12L, "attention.head_count_kv" to 2L)
    check(kv(qwen2, 2048, q4) == 16_515_072L) { "Q4_0 qwen2: 28 * 2048 * (144 + 144)" }
    check(kv(qwen2, 2048) == 28L * 2048 * 2 * 2 * 128 * 2) { "F16 qwen2 uses head dim 128 and 2 kv heads" }

    // qwen3 with explicit key/value lengths (head_dim 128 differs from embedding/heads).
    val qwen3 = model("qwen3", "block_count" to 36L, "embedding_length" to 2560L, "attention.head_count" to 32L,
        "attention.head_count_kv" to 8L, "attention.key_length" to 128L, "attention.value_length" to 128L)
    check(kv(qwen3, 4096) == 36L * 4096 * (8 * 128 * 2) * 2) { "explicit key_length overrides embedding/heads" }

    // gemma3 SWA: 12 layers, pattern default 6 => layers 0-4 and 6-10 window, 5 and 11 full. 4 kv heads of 256.
    val gemma3 = model("gemma3", "block_count" to 12L, "embedding_length" to 2048L, "attention.head_count" to 8L,
        "attention.head_count_kv" to 4L, "attention.key_length" to 256L, "attention.value_length" to 256L, "attention.sliding_window" to 1024L)
    check(kv(gemma3, 8192) == 130_023_424L) { "2 full * 8192 cells + 10 window * min(8192, 1536) cells, 4096 B per cell" }
    check(kv(gemma3, 1000) == 50_331_648L) { "window cells capped at the context: 1024 cells for all 12 layers" }
    check(kv(model("gemma3", "block_count" to 12L, "embedding_length" to 2048L, "attention.head_count" to 8L,
        "attention.head_count_kv" to 4L, "attention.key_length" to 256L, "attention.value_length" to 256L), 8192) == 402_653_184L) {
        "gemma3 without sliding_window is a full cache (llama.cpp swa_type NONE)"
    }
    check(kv(model("gemma2", "block_count" to 4L, "embedding_length" to 2048L, "attention.head_count" to 8L,
        "attention.head_count_kv" to 4L), 4096) == null) { "gemma2 requires sliding_window" }

    // phi3: sliding_window is disabled by llama.cpp, so the cache is full: 32 * 4096 * (32 heads * 96 * 2 bytes * 2).
    val phi3 = model("phi3", "block_count" to 32L, "embedding_length" to 3072L, "attention.head_count" to 32L,
        "attention.head_count_kv" to 32L, "attention.sliding_window" to 2047L)
    check(kv(phi3, 4096) == 1_610_612_736L) { "phi3 ignores sliding_window" }

    // nanbeige: 22 physical blocks run num_loops = 2 times, each pass with its own KV: 44 * 4096 * (8 heads * 128 * 2 bytes * 2).
    val nanbeige = model("nanbeige", "block_count" to 22L, "embedding_length" to 3072L, "attention.head_count" to 48L,
        "attention.head_count_kv" to 8L, "attention.key_length" to 128L, "attention.value_length" to 128L, "num_loops" to 2L)
    check(kv(nanbeige, 4096) == 738_197_504L) { "nanbeige KV spans block_count * num_loops layers" }
    // Degenerate headers stay unknown instead of collapsing the KV estimate to zero.
    check(kv(model("nanbeige", "block_count" to 2147483649L, "embedding_length" to 3072L, "attention.head_count" to 48L,
        "attention.head_count_kv" to 8L, "num_loops" to 2L), 4096) == null) { "looped layer count overflow stays unknown" }
    check(kv(model("llama", "block_count" to 32L, "embedding_length" to 4096L, "attention.head_count" to 32L,
        "attention.head_count_kv" to 0L), 4096) == null) { "zero KV heads on a dense model stay unknown" }

    val loopedWithTable = ModelDescriptor.fromMetadata(meta("nanbeige", "block_count" to 22L, "embedding_length" to 3072L, "attention.head_count" to 48L,
        "attention.head_count_kv" to 8L, "num_loops" to 2L) + ("tensorInfos" to listOf(TensorSpan("blk.0.attn_q.weight", 0, listOf(64L, 64L)))), 1L)
    val plainWithTable = ModelDescriptor.fromMetadata(meta("llama", "block_count" to 22L, "embedding_length" to 3072L, "attention.head_count" to 48L,
        "attention.head_count_kv" to 8L) + ("tensorInfos" to listOf(TensorSpan("blk.0.attn_q.weight", 0, listOf(64L, 64L)))), 1L)
    check(loopedWithTable.streamLayout?.largestBlockBytes == 0L && plainWithTable.streamLayout?.largestBlockBytes != 0L) { "streamLayout: looped=${loopedWithTable.streamLayout} plain=${plainWithTable.streamLayout}" }
    check(loopedWithTable.streamLayout?.requiredWeightsBytes == 16_384L) { "a looped model charges the whole mapped file" }
    check(StreamLayout.charge(loopedWithTable.streamLayout) == 16_384L && StreamLayout.charge(plainWithTable.streamLayout)!! >= StreamLayout.HEADROOM_BYTES) { "no ring headroom for a mapped file" }

    // qwen35 hybrid: 24 layers, attention where (i+1) % 4 == 0 => 6 KV layers; 18 recurrent layers.
    val qwen35 = model("qwen35", "block_count" to 24L, "embedding_length" to 1024L, "attention.head_count" to 4L,
        "attention.head_count_kv" to 2L, "full_attention_interval" to 4L, "ssm.conv_kernel" to 4L, "ssm.inner_size" to 2048L,
        "ssm.state_size" to 128L, "ssm.group_count" to 16L)
    // State per recurrent layer: F32 * ((4-1) * (2048 + 2*16*128) + 128*2048) = 4 * 280576 = 1122304; * 18 layers.
    // Rollback snapshots: llama.cpp keeps (1 + n_rs_seq) state rows per sequence (RuntimeLimits.RECURRENT_SNAPSHOTS).
    check(kv(qwen35, 4096) == 50_331_648L + 18L * 1_122_304L * (1 + RuntimeLimits.RECURRENT_SNAPSHOTS)) { "6 attention layers + 18 recurrent states" }
    // Promoted (24 Nov): the memory verdict uses the same layout as the planner, not UNKNOWN.
    val qwenVerdict = ModelMemory.estimate(qwen35, 4096, Long.MAX_VALUE / 4, true)
    check(qwenVerdict.kvBytes == kv(qwen35, 4096) && qwenVerdict.fit != "UNKNOWN") { "qwen35 verdict: ${qwenVerdict.fit} ${qwenVerdict.kvBytes}" }
    check(kv(model("qwen35", "block_count" to 24L, "embedding_length" to 1024L, "attention.head_count" to 4L,
        "attention.head_count_kv" to 2L, "full_attention_interval" to 4L, "ssm.conv_kernel" to 4L, "ssm.inner_size" to 2048L,
        "ssm.group_count" to 16L), 4096) == null) { "missing ssm.state_size: recurrent state unknown" }

    // granitehybrid: per-layer head_count_kv 0 marks the mamba layers (llama.cpp is_recr = n_head_kv == 0).
    val granite = model("granitehybrid", "block_count" to 4L, "embedding_length" to 1024L, "attention.head_count" to 4L,
        "attention.head_count_kv" to listOf(0L, 2L, 0L, 2L), "ssm.conv_kernel" to 4L, "ssm.inner_size" to 2048L,
        "ssm.state_size" to 128L, "ssm.group_count" to 16L)
    check(kv(granite, 1024) == 2L * 1024 * 2048 + 2L * 1_122_304L * (1 + RuntimeLimits.RECURRENT_SNAPSHOTS)) { "2 attention layers + 2 recurrent states" }

    // deepseek2 MLA: one latent head of 576 = kv_lora_rank 512 + rope 64, keys only (no V tensor).
    val mla = model("deepseek2", "block_count" to 27L, "embedding_length" to 2048L, "attention.head_count" to 16L,
        "attention.head_count_kv" to 1L, "attention.key_length" to 576L, "attention.value_length" to 512L, "attention.kv_lora_rank" to 512L,
        "attention.key_length_mla" to 192L, "attention.value_length_mla" to 128L)
    check(kv(mla, 4096) == 27L * 4096 * 576 * 2) { "MLA caches only the latent key: 27 * 4096 * 576 * 2 bytes" }
    check(kv(model("deepseek2", "block_count" to 27L, "embedding_length" to 2048L, "attention.head_count" to 16L,
        "attention.head_count_kv" to 1L, "attention.key_length" to 576L, "attention.value_length" to 512L, "attention.kv_lora_rank" to 512L), 4096) == null) {
        "deepseek2 without MLA keys is unknown"
    }

    // Per-layer arrays: uniform arrays are read; non-uniform KV classes, wrong lengths and unknown architectures are unknown.
    check(kv(model("llama", "block_count" to 4L, "embedding_length" to 1024L, "attention.head_count" to 8L,
        "attention.head_count_kv" to listOf(2L, 2L, 2L, 2L)), 512) == 4L * 512 * 2 * 128 * 2 * 2) { "uniform array" }
    check(kv(model("llama", "block_count" to 4L, "embedding_length" to 1024L, "attention.head_count" to 8L,
        "attention.head_count_kv" to listOf(2L, 2L, 4L, 4L)), 512) == null) { "non-uniform layers are unknown" }
    check(kv(model("llama", "block_count" to 4L, "embedding_length" to 1024L, "attention.head_count" to 8L,
        "attention.head_count_kv" to listOf(2L, 2L)), 512) == null) { "array length must equal block_count" }
    check(kv(model("mamba", "block_count" to 4L, "embedding_length" to 1024L, "attention.head_count" to 8L), 512) == null) { "unsupported arch" }

    // Missing keys: no head counts, no block count, no key length, or an unparsed key of this architecture => unknown.
    check(kv(model("llama", "block_count" to 4L, "embedding_length" to 1024L), 512) == null) { "no head counts" }
    check(kv(model("llama", "embedding_length" to 1024L, "attention.head_count" to 8L), 512) == null) { "no block_count" }
    check(kv(ModelDescriptor.fromMetadata(meta("llama", "block_count" to 4L, "attention.head_count" to 8L, "attention.head_count_kv" to 8L,
        "embedding_length" to 1001L), 1L), 512) == null) { "1001/8 is not a whole head dimension" }
    val unparsed = meta("llama", "block_count" to 4L, "attention.head_count" to 8L, "attention.head_count_kv" to 8L, "embedding_length" to 1024L)
        .toMutableMap().apply { put("unparsedKeys", setOf("llama.attention.head_count_kv")) }
    check(ModelDescriptor.fromMetadata(unparsed, 1L).kvBytes(512) == null) { "unparsed KV key is never guessed" }

    // Quantized rows need whole blocks: 100 elements per K row fit F16 but not Q8_0; the descriptor reports it.
    val odd = model("llama", "block_count" to 2L, "embedding_length" to 800L, "attention.head_count" to 8L, "attention.head_count_kv" to 1L,
        "attention.key_length" to 100L, "attention.value_length" to 100L)
    check(kv(odd, 512) != null && kv(odd, 512, q8) == null && KvFormatRules.unsupportedReason(odd,q8)!=null && KvFormatRules.unsupportedReason(odd,f16)==null) { "block alignment" }

    // minicpm5_moe (MiniCPM5-15B-A2.5B): 28 layers, 2 KV heads of 128, MoE feed-forward; regression: refused as "KV layout unsupported".
    val minicpm = model("minicpm5_moe", "block_count" to 28L, "embedding_length" to 2048L, "attention.head_count" to 32L,
        "attention.head_count_kv" to 2L, "attention.key_length" to 128L, "attention.value_length" to 128L)
    check(kv(minicpm, 1024) == 29_360_128L) { "minicpm5_moe: 28 * 1024 * (256*2 + 256*2)" }

    // Integration: the memory verdict no longer depends on the old llama/limite allow-list.
    val fit = ModelMemory.estimate(gemma3, 8192, Long.MAX_VALUE / 4, true)
    check(fit.kvBytes == 130_023_424L && fit.maximumContextTokens != null) { "gemma3 now has a KV estimate" }
    println("KV estimator checks passed: llama, qwen2/3, gemma2/3 SWA, phi3, qwen35 and granitehybrid hybrids, MLA, unknown metadata")
}
