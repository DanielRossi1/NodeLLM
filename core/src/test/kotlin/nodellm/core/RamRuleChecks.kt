package nodellm.core

/**
 * One RAM rule for the library models of the phone (SM-A528B, 5.36 GiB total, about 3.4 GiB free): layouts, heads, embeddings and
 * vocabularies are the real header values (see docs/automatic-limits.md); the KV shapes are the real ones except the hybrid Qwen3.5,
 * stood in by dense layers. Verdict, slider ceiling, automatic limits, planner and the reserve sent to the loader must agree.
 */
fun main() {
    val mib = 1L shl 20; val total = 5_619_449_856L; val free = 3400 * mib
    fun model(name: String, arch: String, bytes: Long, layers: Long, kvHeads: Long, dim: Long, ctx: Long, heads: Long, emb: Long, vocab: Long, layout: StreamLayout) =
        ModelDescriptor(arch, name, "Q4_K_M", listOf("text"), ctx, bytes, layers = layers, keyDimensions = dim, valueDimensions = dim, kvHeads = kvHeads, streamLayout = layout,
            embeddingLength = emb, attentionHeads = heads, vocabularySize = vocab)
    val q35b4 = model("Qwen3.5-4B", "qwen3", 2_793_675_360, 32, 4, 128, 262144, 16, 2560, 248320, StreamLayout(521482240, 73747200, 2729969664, false, 2729969664))
    val q35b2 = model("Qwen3.5-2B", "qwen3", 1_280_835_840, 24, 2, 256, 262144, 8, 2048, 248320, StreamLayout(417185792, 38556288, 1269873920, false, 1269873920))
    val minicpm2 = model("MiniCPM5-2B", "llama", 1_561_318_368, 42, 2, 128, 131072, 16, 2048, 130560, StreamLayout(369754112, 29937664, 1556172800, false, 1556172800))
    val minicpm15 = model("MiniCPM5-15B", "minicpm5_moe", 9_115_883_936, 28, 2, 128, 524288, 32, 2048, 130560, StreamLayout(369754112, 344617600, 904315776, true, 9110733696))
    val nanbeige = model("Nanbeige4.3-3B", "nanbeige", 2_793_675_360, 44, 8, 128, 524288, 48, 3072, 166144, StreamLayout(2789707776, 0, 2789707776, false, 2789707776, true))
    val qwen3q8 = model("Qwen3-4B Q8", "qwen3", 4_280_405_792, 36, 8, 128, 40960, 32, 2560, 151936, StreamLayout(413276160, 107254784, 4274448384, false, 4274448384))
    val qwen3vl = model("Qwen3-VL-2B", "qwen3vl", 1_107_409_952, 28, 8, 128, 262144, 16, 2048, 151936, StreamLayout(255260672, 32113664, 1101457408, false, 1101457408))
    fun memory(d: ModelDescriptor, ctx: Int, avail: Long = free) = ModelMemory.estimate(d, ctx, avail, true, KvFormat.F16, totalBytes = total)

    // Dense models whose weights the resident budget cannot take run mapped from the page cache, and the verdict says so (before: INSUFFICIENT).
    for (ctx in listOf(2048, 8192)) {
        val m = memory(q35b4, ctx)
        check(m.fit == "FITS_WITH_STREAMING" && m.placement == WeightPlacement.MAPPED && m.assessment()["placementLabel"] == "fits, mapped from storage (slower)") { "Qwen3.5-4B $ctx: ${m.fit} ${m.placement}" }
        check(LoadPlanner.plan(q35b4, KvFormat.F16, free, total, null, false, ctx, false).streamed)
    }
    // Models that fit resident keep the plain verdict.
    for (d in listOf(q35b2, minicpm2, qwen3vl)) check(memory(d, 8192).let { it.fit == "LIKELY_FITS" && it.placement == WeightPlacement.RESIDENT }) { "${d.name} resident" }
    // MiniCPM5-15B at 8192 is charged at least the measured 565 MiB compute buffer.
    check(memory(minicpm15, 8192).computeBytes >= 565 * mib && memory(minicpm15, 8192).fit == "FITS_WITH_STREAMING")
    // Nanbeige (looped graph): mapped at 2048; the ceiling follows the page-cache room and anonymous memory, not the file counted twice.
    check(memory(nanbeige, 2048).let { it.fit == "FITS_WITH_STREAMING" && it.placement == WeightPlacement.MAPPED })
    check(memory(nanbeige, 2048, 3900 * mib).maximumContextTokens!! > memory(nanbeige, 2048).maximumContextTokens!!)
    // Phone: the looped Nanbeige loaded and generated mapped at 4096 with 3.1 GiB free (weights are evictable page cache; only KV and compute are anonymous).
    check(memory(nanbeige, 4096, 3100 * mib).let { it.fit == "FITS_WITH_STREAMING" && it.placement == WeightPlacement.MAPPED }) { "nanbeige 4096 mapped at 3.1 GiB free" }
    // Qwen3-4B Q8 does not fit the page cache: block ring, charged with the 1 GiB margin, and the ceiling is real.
    memory(qwen3q8, 2048).let { check(it.fit == "FITS_WITH_STREAMING" && it.placement == WeightPlacement.RING && it.estimatedRequiredBytes!! >= StreamLayout.RING_MARGIN_BYTES) { "$it" } }
    // Qwen3-VL-2B has a real KV layout now: a finite ceiling instead of the trained 262144.
    check(qwen3vl.kvBytes(2048) == 224 * mib && memory(qwen3vl, 2048).maximumContextTokens!! in 4096 until 262144)
    // The slider ceiling is the largest context that still fits, one more does not.
    val ceiling = memory(q35b4, 2048).maximumContextTokens!!
    check(memory(q35b4, ceiling).fit != "INSUFFICIENT" && memory(q35b4, ceiling + 1024).fit == "INSUFFICIENT") { "ceiling $ceiling" }
    // Automatic limits and the planner follow the same rule; the reserve sent to the loader uses the placement of the verdict.
    check(AutomaticLimits.compute(q35b4, KvFormat.F16, free, null, streamed = true).contextSize in 2048..ceiling) { "auto ${AutomaticLimits.compute(q35b4, KvFormat.F16, free, null, streamed = true)} ceiling $ceiling" }
    check(StreamingReserve.nativeBytes(q35b4, 8192, KvFormat.F16, free) == MemoryNeed.reserve(q35b4, 8192, KvFormat.F16, WeightPlacement.MAPPED))
    check(StreamingReserve.nativeBytes(qwen3q8, 2048, KvFormat.F16, free) == MemoryNeed.reserve(qwen3q8, 2048, KvFormat.F16, WeightPlacement.RING))
    check(StreamingReserve.nativeBytes(q35b4, 8192, KvFormat.F16, null) == MemoryNeed.reserve(q35b4, 8192, KvFormat.F16, WeightPlacement.RING)) { "unknown RAM: the larger ring reserve" }
    // qwen3vl is a supported architecture: its KV layout is read from the header.
    val header = ModelDescriptor.fromMetadata(mapOf("general.architecture" to "qwen3vl", "qwen3vl.block_count" to 28L, "qwen3vl.embedding_length" to 2048L,
        "qwen3vl.attention.head_count" to 16L, "qwen3vl.attention.head_count_kv" to 8L, "qwen3vl.context_length" to 262144L, "vocabularySize" to 151936L), 1_107_409_952L)
    check(header.kvBytes(2048) == 224 * mib && header.attentionHeads == 16L && header.vocabularySize == 151936L) { "qwen3vl header: ${header.kvBytes(2048)}" }
    // A vision model with its projector charged as resident weights (+694 MiB): the window is chosen with the pair reserved, never the streamed plan that drops it.
    val pair = qwen3vl.copy(bytes = qwen3vl.bytes + ProjectorMemory.extraBytes(445_053_216L))
    val joint = LoadPlanner.residentPlan(pair, KvFormat.F16, free, total, null, true, 2048)!!
    check(!joint.streamed && joint.context >= 2048 && memory(pair, joint.context).fit == "LIKELY_FITS") { "automatic with projector: $joint" }
    val manual = LoadPlanner.residentPlan(pair, KvFormat.F16, free, total, null, false, 262144)!!
    check(!manual.streamed && manual.context in 2048..joint.context && memory(pair, manual.context).fit == "LIKELY_FITS") { "manual 262144 reduced to $manual" }
    check(LoadPlanner.residentPlan(pair, KvFormat.F16, 600 * mib, total, null, true, 2048) == null) { "no resident window: text-only" }
    // The slider offers exactly what Load accepts, for every library model and a range of free RAM: each offered window plans, the next one
    // does not, the automatic plan stays within it and the verdict ceiling lies between the last offered step and the next.
    var windows = 0
    for (d in listOf(q35b4, q35b2, minicpm2, minicpm15, nanbeige, qwen3q8, qwen3vl)) for (avail in listOf(1900L, 2400L, 3000L, 3400L, 4000L, 6000L).map { it * mib }) {
        val choice = ContextChoice.table(d, KvFormat.F16, avail, total, null, 1200)
        fun plans(ctx: Int) = runCatching { LoadPlanner.plan(d, KvFormat.F16, avail, total, null, false, ctx, false) }.isSuccess
        if (!choice.canLoad) { check(!plans(choice.minimum)) { "${d.name} @${avail shr 20}: refused row loads" }; continue }
        for (row in choice.rows) { check(plans(row.context)) { "${d.name} @${avail shr 20}: offered ${row.context} is refused by Load" }; windows++ }
        val next = ContextChoice.steps(choice.minimum, ContextChoice.maximum(d)).firstOrNull { it > choice.maximum }
        if (next != null) check(!plans(next)) { "${d.name} @${avail shr 20}: ${next} loads but the slider stops at ${choice.maximum}" }
        val exact = ModelMemory.estimate(d, choice.maximum, avail, true, KvFormat.F16, totalBytes = total).maximumContextTokens!!
        check(exact >= choice.maximum && (next == null || exact < next)) { "${d.name} @${avail shr 20}: verdict ceiling $exact vs slider ${choice.maximum}" }
        val auto = runCatching { LoadPlanner.plan(d, KvFormat.F16, avail, total, null, true, 2048, false) }.getOrNull()
        check(auto == null || auto.context <= choice.maximum && plans(auto.context)) { "${d.name} @${avail shr 20}: automatic ${auto?.context} beyond ${choice.maximum}" }
    }
    println("RAM rule checks passed ($windows offered windows all load): mapped, resident, ring and looped verdicts, slider ceiling, planner and loader reserve agree")
}
