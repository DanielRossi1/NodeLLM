package nodellm.gateway

import nodellm.core.AutomaticLimits
import nodellm.core.KvFormat
import nodellm.core.ModelDescriptor

/**
 * Adds the Automatic-preset verdict to a Hub RAM estimate, so a search result is judged the way a new model will really be loaded
 * (Automatic is the default for new models) and not only at one fixed context. Computed by the same [AutomaticLimits] the loader uses,
 * from the free RAM, credit and total RAM the estimate itself reported; the node's own instructions are not known before the
 * download, so the answer limit is the estimate without them.
 */
internal object AutomaticEstimate {
    fun attach(result: Any): Any {
        val fields = result as? Map<*, *> ?: return result
        val descriptor = fields["descriptor"] as? ModelDescriptor ?: return result
        val memory = fields["memory"] as? Map<*, *> ?: return result
        if (descriptor.isSpeechModel || descriptor.isImageModel || fields["projector"] != null || descriptor.notLoadable != null) return result
        val free = (memory["ramAvailableBytes"] as? Number)?.toLong() ?: return result
        val total = (memory["totalRamBytes"] as? Number)?.toLong()
        val credit = (memory["ownCreditBytes"] as? Number)?.toLong() ?: 0L
        val released = if (credit > 0) AutomaticLimits.Loaded(sameModel = false, kvBytes = credit, cacheResident = true) else null
        return fields + ("automatic" to describe(descriptor, free, total, released))
    }

    fun describe(descriptor: ModelDescriptor, free: Long, total: Long?, loaded: AutomaticLimits.Loaded?): Map<String, Any?> {
        val resident = AutomaticLimits.compute(descriptor, KvFormat.F16, free, loaded, false, total)
        // Streaming is the loader's fallback when resident weights plus the minimum context do not fit.
        val streamed = if (resident.fits == true) null else AutomaticLimits.compute(descriptor, KvFormat.F16, free, loaded, true, total)
        val chosen = if (streamed?.fits == true) streamed else resident
        val verdict = when (chosen.fits) { true -> if (chosen.streamed) "FITS_WITH_STREAMING" else "LIKELY_FITS"; false -> "INSUFFICIENT"; null -> "UNKNOWN" }
        return mapOf("fit" to verdict, "contextSize" to chosen.contextSize, "maximumTokens" to chosen.maximumTokens, "kvBytes" to chosen.kvBytes,
            "streamed" to chosen.streamed, "ramLimited" to chosen.ramLimited, "kvCache" to KvFormat.F16.key.name)
            .filterValues { it != null }
    }
}
