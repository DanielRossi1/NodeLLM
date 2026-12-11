package nodellm.core

import java.io.File

/** Streamed weights from the tensor table: packed sizes, the OLMoE layout (real header sizes) and the GGUF table parser. */
fun main() {
    val mib = 1L shl 20
    check(GgmlTypes.bytes(2, dims(2048, 50304)) == 57950208L && GgmlTypes.bytes(3, dims(1024, 2048, 64)) == 83886080L)
    check(GgmlTypes.bytes(14, dims(2048, 50304)) == 84510720L && GgmlTypes.bytes(99, dims(32)) == null)
    check(GgmlTypes.bytes(2, dims(33)) == null) { "a partial block is not a tensor size" }

    // OLMoE-1B-7B Q4_0 (16 blocks, 64 experts), sizes from the real header: pre 57950208, post 84518912 (Q6_K output),
    // blocks 0-1 with a Q4_1 down projection (244875264 packed), the others 236486656, 9994240 B non-expert per block.
    val olmoe = StreamLayout.from(olmoeTensors())!!
    check(olmoe.fixedBytes == 142469120L && olmoe.largestBlockBytes == 244875264L) { "$olmoe" }
    check(olmoe.nonExpertBytes == 302376960L && olmoe.mixture) { "$olmoe" }
    check(olmoe.requiredWeightsBytes == 302376960L) { "mixture needs the cheaper plan: ${olmoe.requiredWeightsBytes}" }
    check(StreamLayout.charge(olmoe) == 302376960L + StreamLayout.HEADROOM_BYTES) { "a mixture keeps the 512 MiB headroom" }
    val model = ModelDescriptor.fromMetadata(mapOf("general.architecture" to "olmoe", "olmoe.block_count" to 16L,
        "olmoe.embedding_length" to 2048L, "olmoe.attention.head_count" to 16L, "olmoe.context_length" to 4096L,
        "tensorInfos" to olmoeTensors()), 3_944_815_424L)
    check(model.kvBytes(2048, KvCacheMode.F16) == 256L * mib)
    check(ModelMemory.estimate(model, 2048, 2048 * mib, true, streamed = true).fit == "FITS_WITH_STREAMING")
    check(ModelMemory.estimate(model, 2048, 1100 * mib, true, streamed = true).fit == "INSUFFICIENT")

    // Dense model: fixed bytes plus a ring of three of the largest block; the packed size is the sum of aligned tensors.
    val dense = listOf(TensorSpan("token_embd.weight", 0, dims(4, 2)), TensorSpan("blk.0.attn_q.weight", 0, dims(16, 2)),
        TensorSpan("blk.1.attn_q.weight", 0, dims(16, 4)), TensorSpan("output.weight", 0, dims(4, 2)))
    val layout = StreamLayout.from(dense)!!
    check(layout.fixedBytes == 64L + 64L && layout.largestBlockBytes == 256L && !layout.mixture) { "$layout" }
    check(layout.requiredWeightsBytes == 128L + 3 * 256L)
    check(StreamLayout.from(listOf(TensorSpan("blk.0.x.weight", 99, dims(32)))) == null) { "unknown type stays unknown" }
    check(StreamLayout.from(listOf(TensorSpan("token_embd.weight", 0, dims(4)))) == null) { "no block: nothing to stream" }

    // The header parser reads the tensor table after the metadata; the streamed layout comes from it.
    val file = File.createTempFile("nodellm-tensors", ".gguf")
    try {
        GgufTestFile.write(file, emptyMap(), dense)
        val parsed = ModelDescriptor.inspect(file)
        check(parsed.streamLayout == layout) { "parsed layout ${parsed.streamLayout}" }
        val raw = GgufMetadata.read(file)
        check("tensorInfos" !in raw && "tensorStream" in raw) { "tensor table aggregated without retention" }
    } finally { file.delete() }
    // Individually valid tensor sizes whose sums overflow stay unknown instead of wrapping negative.
    val huge = listOf(1_000_000_000_000_000_000L, 1_000_000_000_000_000_000L, 1_000_000_000_000_000_000L)
        .map { TensorSpan("blk.0.a.weight", 0, listOf(it)) }
    check(StreamLayout.from(huge) == null) { "overflowing tensor sums stay unknown" }
    check(StreamLayout.from(listOf(TensorSpan("blk.0.a.weight", 0, listOf(2305843009213693950L)))) == null) { "align overflow stays unknown" }
    println("Stream layout checks passed: packed sizes, OLMoE golden layout and verdict, dense ring, GGUF tensor table")
}

private fun dims(vararg values: Int): List<Long> = values.map { it.toLong() }

internal fun olmoeTensors(): List<TensorSpan> {
    val f32 = 0; val q4_0 = 2; val q4_1 = 3; val q6_k = 14
    val tensors = mutableListOf(TensorSpan("token_embd.weight", q4_0, dims(2048, 50304)),
        TensorSpan("output_norm.weight", f32, dims(2048)), TensorSpan("output.weight", q6_k, dims(2048, 50304)))
    for (block in 0 until 16) {
        val p = "blk.$block."
        tensors += listOf(TensorSpan(p + "attn_norm.weight", f32, dims(2048)), TensorSpan(p + "attn_q.weight", q4_0, dims(2048, 2048)),
            TensorSpan(p + "attn_k.weight", q4_0, dims(2048, 2048)), TensorSpan(p + "attn_v.weight", q4_0, dims(2048, 2048)),
            TensorSpan(p + "attn_output.weight", q4_0, dims(2048, 2048)), TensorSpan(p + "attn_q_norm.weight", f32, dims(2048)),
            TensorSpan(p + "attn_k_norm.weight", f32, dims(2048)), TensorSpan(p + "ffn_norm.weight", f32, dims(2048)),
            TensorSpan(p + "ffn_gate_inp.weight", f32, dims(2048, 64)), TensorSpan(p + "ffn_gate_exps.weight", q4_0, dims(2048, 1024, 64)),
            TensorSpan(p + "ffn_up_exps.weight", q4_0, dims(2048, 1024, 64)),
            TensorSpan(p + "ffn_down_exps.weight", if (block < 2) q4_1 else q4_0, dims(1024, 2048, 64)))
    }
    return tensors
}
