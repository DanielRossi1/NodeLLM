package nodellm.gateway

import nodellm.core.KvCacheMode

/**
 * A KV cache below F16 can degrade tool calling on small models; llama.cpp documents the same risk for extreme KV quantization.
 * This is a warning only: the run and the admission rules are unchanged.
 */
internal object KvPrecisionNote {
    /** The line in the master's Administration engine text (see web/model-cache.js, which states the same risk). */
    const val ADMIN_TEXT = "Below F16 tool calls can degrade on small models (llama.cpp warns about extreme KV quantization)."

    /** The run diagnostic for a turn that offers tools with [cache]; null for F16 or for a turn without tools. */
    fun forRun(cache: KvCacheMode?, toolsOffered: Boolean): String? =
        if (!toolsOffered || cache == null || cache == KvCacheMode.F16) null
        else "KV cache ${cache.name} is below F16: tool calls may be less reliable (llama.cpp warns about extreme KV quantization)."
}
