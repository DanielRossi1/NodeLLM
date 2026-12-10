package nodellm.core

/**
 * Opt-in automatic KV ladder (master setting "KV auto"; docs/kv-cache.md). Walks [KvFormat.LADDER] from F16 downwards and
 * returns the first format the model supports whose weights + KV + compute buffer fit the resident budget. The default
 * setting never calls this: F16 stays selected whenever it fits, and quantized formats change the output (measured KL in the doc).
 */
object KvAuto {
    data class Choice(val format: KvFormat, val kvBytes: Long?, val fits: Boolean, val reason: String)

    fun choose(descriptor: ModelDescriptor, context: Int, availableBytes: Long, totalBytes: Long?, microBatch: Int = RuntimeLimits.MICRO_BATCH,
               ladder: List<KvFormat> = KvFormat.LADDER): Choice {
        val budget = ResidentBudget.bytes(availableBytes, totalBytes)
        var last: Choice? = null
        for (format in ladder) {
            if (KvFormatRules.unsupportedReason(descriptor, format) != null) continue
            val kv = descriptor.kvBytes(context, format, microBatch) ?: return Choice(KvFormat.F16, null, false, "KV layout unknown: keeping F16")
            val required = Math.addExact(Math.addExact(descriptor.bytes, kv), ComputeBuffer.bytes(descriptor, context, WeightPlacement.RESIDENT, format.flashRequired))
            val choice = Choice(format, kv, required <= budget, if (required <= budget) "${format.label} fits" else "${format.label} does not fit")
            if (choice.fits) return choice
            last = choice
        }
        return last ?: Choice(KvFormat.F16, null, false, "No supported KV format")
    }
}
