package nodellm.core

/**
 * One row of the per-model KV format list. Sizes are estimates from metadata (ModelMemory / AutomaticLimits), not measurements.
 * [fitsRam] is null when the fit is unknown; [fitsWithLessContext] means the format fits below the requested context.
 */
data class KvFormatVerdict(val format: KvCacheMode, val supported: Boolean, val reason: String?,
                           val kvBytesCurrent: Long?, val kvBytesAutomatic: Long?, val automaticContext: Int,
                           val fit: String, val fitsRam: Boolean?, val fitsTotalRam: Boolean?,
                           val maximumContextTokens: Int?, val fitsWithLessContext: Boolean, val recommended: Boolean) {
    fun view(): Map<String, Any?> = mapOf("format" to format.name, "ggmlType" to format.ggmlType, "quantized" to format.quantized,
        "blockSize" to format.blockSize, "supported" to supported, "reason" to reason, "kvBytesCurrent" to kvBytesCurrent,
        "kvBytesAutomatic" to kvBytesAutomatic, "automaticContext" to automaticContext, "fit" to fit, "fitsRam" to fitsRam,
        "fitsTotalRam" to fitsTotalRam, "maximumContextTokens" to maximumContextTokens,
        "fitsWithLessContext" to fitsWithLessContext, "recommended" to recommended)
}

/** Format of one load ([KvFormatFilter.effective]) and the reason it differs from the saved one, or null. */
data class FormatPick(val format: KvFormat, val reason: String?)

/** [fellBack]: the saved format was refused and [format] is used instead; [reason] says why. */
data class FormatChoice(val format: KvCacheMode, val fellBack: Boolean, val reason: String?)

/** Evaluates every KV format for one model: compatibility from [KvFormatRules], RAM fit from [ModelMemory]. */
object KvFormatFilter {
    fun evaluate(descriptor: ModelDescriptor, context: Int, availableBytes: Long, totalBytes: Long,
                 observedWeights: Long? = null): List<KvFormatVerdict> {
        val current = context.coerceIn(128, RuntimeLimits.MAX_CONTEXT)
        val rows = KvCacheMode.entries.map { format ->
            val reason = KvFormatRules.unsupportedReason(descriptor, format)
            val automatic = AutomaticLimits.compute(descriptor, format, availableBytes, null, totalBytes = totalBytes).contextSize
            val estimate = ModelMemory.estimate(descriptor, current, availableBytes, true, format, observedWeights, totalBytes = totalBytes)
            val total = ModelMemory.estimate(descriptor, current, totalBytes, true, format, null)
            val fitsRam = if (reason == null) verdict(estimate.fit) else null
            val fitsTotalRam = if (reason == null) verdict(total.fit) else null
            val maximum = estimate.maximumContextTokens
            KvFormatVerdict(format, reason == null, reason, descriptor.kvBytes(current, format),
                descriptor.kvBytes(automatic, format), automatic, estimate.fit, fitsRam, fitsTotalRam,
                maximum, fitsWithLessContext = fitsRam == false && (maximum ?: 0) >= 128, recommended = false)
        }
        val pick = recommendation(rows)
        return rows.map { it.copy(recommended = it.format == pick) }
    }

    /** What a load uses: the stored format when the model accepts it, else the recommendation for [context] (null when none). */
    fun effectiveFormat(stored: KvCacheMode, descriptor: ModelDescriptor, context: Int, availableBytes: Long, totalBytes: Long): FormatChoice {
        val reason = KvFormatRules.unsupportedReason(descriptor, stored) ?: return FormatChoice(stored, false, null)
        val rows = evaluate(descriptor, context, availableBytes, totalBytes)
        val format = recommendation(rows) ?: KvCacheMode.F16
        return FormatChoice(format, true, "Saved ${stored.name} is not supported for this model: $reason")
    }

    /**
     * The format a load of [stored] uses. A symmetric saved format follows [effectiveFormat]. An asymmetric one that the model
     * refuses falls back to F16 for this load only (the saved pair stays stored); it never silently keeps one half.
     */
    fun effective(stored: KvFormat, descriptor: ModelDescriptor, context: Int, availableBytes: Long, totalBytes: Long): FormatPick {
        if (stored.symmetric) effectiveFormat(stored.key, descriptor, context, availableBytes, totalBytes).let { return FormatPick(KvFormat.symmetric(it.format), it.reason) }
        val reason = KvFormatRules.unsupportedReason(descriptor, stored) ?: return FormatPick(stored, null)
        return FormatPick(KvFormat.F16, "Saved ${stored.label} is not supported for this model: $reason")
    }

    private fun verdict(fit: String): Boolean? = when (fit) { "LIKELY_FITS", "FITS_WITH_STREAMING" -> true; "INSUFFICIENT" -> false; else -> null }

    /**
     * Fastest supported format that fits at the requested context; then formats whose fit is unknown; otherwise the
     * format that gives the largest context below the request (ties keep RECOMMENDATION_ORDER). Null when none is usable.
     */
    fun recommendation(rows: List<KvFormatVerdict>): KvCacheMode? {
        val ordered = KvFormatRules.RECOMMENDATION_ORDER.mapNotNull { format -> rows.find { it.format == format && it.supported } }
        val smaller = ordered.filter { it.fitsWithLessContext }.sortedByDescending { it.maximumContextTokens ?: 0 }
        return (ordered.firstOrNull { it.fitsRam == true } ?: ordered.firstOrNull { it.fitsRam == null } ?: smaller.firstOrNull())?.format
    }
}
