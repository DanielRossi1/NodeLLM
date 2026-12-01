package nodellm.core

/** Per-model KV format filter: compatibility from metadata, RAM fit, recommendation (F16, then Q8_0, then Q4_0). */
fun main() {
    val mib = 1L shl 20
    // MiniCPM5-like layout: 42 layers, 2 KV heads, head width 128 (block-aligned for every quantized format).
    val minicpm = ModelDescriptor("llama", "minicpm5-like", "Q4_K_M", listOf("text"), 32768, 1_000_000L,
        layers = 42, keyDimensions = 128, valueDimensions = 128, kvHeads = 2)
    val ram = 4096L * mib; val total = 8192L * mib
    val rows = KvFormatFilter.evaluate(minicpm, 2048, ram, total)
    check(rows.map { it.format } == KvCacheMode.entries) { "every runtime format is listed once" }
    check(rows.all { it.supported && it.reason == null }) { "block-aligned head widths support every format" }
    check(rows.all { it.kvBytesCurrent == minicpm.kvBytes(2048, it.format) && it.kvBytesAutomatic != null }) { "sizes come from the estimator" }
    check(rows.single { it.format == KvCacheMode.F16 }.recommended && rows.count { it.recommended } == 1) { "ample RAM recommends F16" }
    check(rows.single { it.format == KvCacheMode.Q8_0 }.kvBytesCurrent!! < rows.single { it.format == KvCacheMode.F16 }.kvBytesCurrent!!)
    check(rows.single { it.format == KvCacheMode.Q4_0 }.kvBytesCurrent!! < rows.single { it.format == KvCacheMode.Q8_0 }.kvBytesCurrent!!)
    check(rows.all { it.fitsTotalRam == true && it.fitsRam == true })

    // Head width 100 is not a multiple of 32: quantized formats are refused with the reason, unquantized ones stay.
    val odd = minicpm.copy(keyDimensions = 100, valueDimensions = 100)
    val oddRows = KvFormatFilter.evaluate(odd, 2048, ram, total)
    for (row in oddRows) {
        if (row.format.quantized) check(!row.supported && row.reason!!.contains("100") && row.fitsRam == null && !row.recommended) { row.format.name }
        else check(row.supported && row.reason == null) { row.format.name }
    }
    check(oddRows.single { it.recommended }.format == KvCacheMode.F16)

    // Only the window layers have an odd width: the full layers do not need the rule, but the window cache does.
    val windowOdd = minicpm.copy(layers = 4, slidingLayers = 3, slidingWindow = 1025, windowKv = KvClass(2, 100, 100))
    check(KvFormatRules.unsupportedReason(windowOdd, KvCacheMode.Q8_0)?.contains("100") == true)

    // Low RAM: weights plus margin plus the Q8_0 cache at 2048 fit, the F16 cache does not, so Q8_0 is recommended.
    val small = minicpm.copy(bytes = 1L * mib)
    val q8Need = small.kvBytes(2048, KvCacheMode.Q8_0)!! + small.bytes + RuntimeLimits.RUNTIME_MARGIN_BYTES
    // Total RAM is twice the free RAM here: the resident budget is the smaller of half the total and free RAM plus the allowance.
    val lowRows = KvFormatFilter.evaluate(small, 2048, q8Need, q8Need * 2)
    check(lowRows.single { it.format == KvCacheMode.F16 }.fitsRam == false) { "F16 does not fit" }
    check(lowRows.single { it.format == KvCacheMode.Q8_0 }.fitsRam == true) { "Q8_0 fits" }
    check(lowRows.single { it.recommended }.format == KvCacheMode.Q8_0) { "low RAM recommends Q8_0" }
    check(lowRows.single { it.format == KvCacheMode.F16 }.let { it.fitsWithLessContext == ((it.maximumContextTokens ?: 0) >= 128) })

    // Nothing fits at 2048 but Q4_0 fits below it: the largest-context format that fits smaller is recommended.
    val q4Need = small.kvBytes(2048, KvCacheMode.Q4_0)!! + small.bytes + RuntimeLimits.RUNTIME_MARGIN_BYTES
    val tight = KvFormatFilter.evaluate(small, 2048, q4Need - 1, (q4Need - 1) * 2)
    check(tight.all { it.fitsRam == false } && tight.single { it.format == KvCacheMode.Q4_0 }.fitsWithLessContext) { "nothing fits at 2048" }
    check(tight.single { it.recommended }.format == KvCacheMode.Q4_0) { "largest context below the request wins" }

    // Layout unknown (architecture without metadata): quantized formats are refused, F16 (no block constraint) stays usable
    // with an unknown fit, so it is the only recommendation.
    val unknown = KvFormatFilter.evaluate(minicpm.copy(architecture = "unknown"), 2048, ram, total)
    for (row in unknown) {
        if (row.format.quantized) check(!row.supported && row.reason!!.contains("unknown") && row.fitsRam == null) { row.format.name }
        else check(row.supported && row.reason == null) { row.format.name }
    }
    check(unknown.single { it.recommended }.format == KvCacheMode.F16) { "unknown layout recommends F16" }

    // Native contract: ggml type ids of the formats the adapter accepts.
    check(KvCacheMode.entries.associateWith { it.ggmlType } == mapOf(KvCacheMode.F32 to 0, KvCacheMode.F16 to 1, KvCacheMode.Q4_0 to 2,
        KvCacheMode.Q4_1 to 3, KvCacheMode.Q5_0 to 6, KvCacheMode.Q5_1 to 7, KvCacheMode.Q8_0 to 8, KvCacheMode.IQ4_NL to 20, KvCacheMode.BF16 to 30))
    println("KV format checks passed: compatibility, block alignment, RAM fit, recommendation, unknown layout")
}
