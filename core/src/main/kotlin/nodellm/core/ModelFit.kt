package nodellm.core

/** Distinguishes a model that cannot fit from a context setting that cannot fit now. */
object ModelFit {
    fun canConfigure(memory: ModelMemory, loaded: Boolean=false): Boolean =
        loaded || memory.contextSize<=RuntimeLimits.LEGACY_CONTEXT || memory.fit=="LIKELY_FITS" ||
            memory.streamed && memory.fit=="FITS_WITH_STREAMING"
    fun assess(memory: ModelMemory, loaded: Boolean=false, residentKvBytes: Long=0): Map<String,Any?> {
        require(residentKvBytes>=0)
        val required=memory.estimatedRequiredBytes
        val after=runCatching { Math.addExact(memory.budgetBytes,residentKvBytes) }.getOrDefault(Long.MAX_VALUE)
        val verdict=when {
            loaded -> "LOADED"
            memory.fit!="INSUFFICIENT" -> memory.fit
            required!=null && residentKvBytes>0 && required<=after -> "AFTER_UNLOAD"
            (memory.maximumContextTokens ?: 0)>=2048 -> "REDUCE_CONTEXT"
            else -> "INSUFFICIENT"
        }
        return memory.assessment()+mapOf("fit" to verdict,"alreadyLoaded" to loaded,"residentKvBytes" to residentKvBytes,
            "ramAfterKvReleaseBytes" to after,"assessmentScope" to if(loaded)"CURRENT_LOADED_CONFIGURATION" else "NEW_LOAD",
            "note" to "Current free RAM includes Android reclaimable memory. Only initialized KV buffers are shown as a possible unload allowance; weights are not credited twice. Context and runtime reserve affect the result. Switch peaks and resident RAM can differ from allocations.")
    }
}
