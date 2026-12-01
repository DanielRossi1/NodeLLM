package nodellm.gateway

import nodellm.core.GenerationOutcome

/**
 * Device timings of one generation with its token counts, so a job and a conversation turn report the same fields
 * (decode tokens per second needs both completionTokens and decodeMs). Null when the runtime reported no timings.
 */
fun GenerationOutcome.timingsView(): Map<String, Any?>? = timings?.let { measured ->
    buildMap {
        putAll(measured.view())
        promptTokens?.let { put("promptTokens", it) }
        completionTokens?.let { put("completionTokens", it) }
    }
}
