package nodellm.core

/**
 * Inputs of the pre-load estimates: the KV a release really frees (lazy cache: the written share), the preset's explicit micro-batch
 * entering KV and compute estimates, and per-block head arrays of looped architectures (replicated per loop as llama.cpp does).
 */
fun main() {
    val mib = LibraryFixtures.MIB
    // A 32K-token KV buffer of which only 290 MiB were written releases 290 MiB, never the whole buffer; unknown residency keeps the buffer.
    check(AutomaticLimits.Loaded.releasableKv(1_600 * mib, 290 * mib) == 290 * mib)
    check(AutomaticLimits.Loaded.releasableKv(1_600 * mib, 0L) == 0L && AutomaticLimits.Loaded.releasableKv(1_600 * mib, null) == 1_600 * mib)
    check(AutomaticLimits.Loaded.releasableKv(100 * mib, 400 * mib) == 100 * mib && AutomaticLimits.Loaded.releasableKv(null, null) == 0L)

    // A preset micro-batch of 2048 is charged: compute buffer and the resident need grow against the automatic 256.
    val model = LibraryFixtures.q35b2
    val automatic = ModelPreset(contextSize = 8192)
    val manual = automatic.copy(microBatchSize = 2048)
    check(model.forPreset(automatic).microBatchOverride == null && model.forPreset(manual).microBatchOverride == 2048)
    val base = MemoryNeed.resident(model.forPreset(automatic), 8192, KvFormat.F16, model.bytes)!!
    val big = MemoryNeed.resident(model.forPreset(manual), 8192, KvFormat.F16, model.bytes)!!
    check(big.computeBytes > 4 * base.computeBytes && big.requiredBytes > base.requiredBytes) { "ubatch 2048 compute ${big.computeBytes} vs ${base.computeBytes}" }
    check(ModelMemory.estimate(model.forPreset(manual), 8192, 3400 * mib, true, KvFormat.F16, totalBytes = LibraryFixtures.TOTAL).estimatedRequiredBytes!! >
        ModelMemory.estimate(model.forPreset(automatic), 8192, 3400 * mib, true, KvFormat.F16, totalBytes = LibraryFixtures.TOTAL).estimatedRequiredBytes!!)

    // Looped nanbeige: head arrays of block_count entries equal the scalar layout of block_count * loops layers.
    fun nanbeige(heads: Any, kvHeads: Any) = ModelDescriptor.fromMetadata(mapOf("general.architecture" to "nanbeige", "nanbeige.block_count" to 11L, "nanbeige.num_loops" to 4L,
        "nanbeige.embedding_length" to 3072L, "nanbeige.attention.head_count" to heads, "nanbeige.attention.head_count_kv" to kvHeads,
        "nanbeige.context_length" to 524288L, "vocabularySize" to 166144L), 2_793_675_360L)
    val scalar = nanbeige(48L, 8L).kvBytes(4096)
    check(scalar != null) { "scalar nanbeige layout" }
    check(nanbeige(List(11) { 48L }, List(11) { 8L }).kvBytes(4096) == scalar) { "per-block arrays replicated per loop" }
    check(nanbeige(List(44) { 48L }, List(44) { 8L }).kvBytes(4096) == scalar) { "per-layer arrays unchanged" }
    check(nanbeige(List(7) { 48L }, List(7) { 8L }).kvBytes(4096) == null) { "an array of neither length stays unknown" }
    println("Load credit checks passed: written-KV credit, preset micro-batch in estimates, looped per-block arrays")
}
