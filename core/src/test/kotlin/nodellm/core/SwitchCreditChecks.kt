package nodellm.core

/** Switching models: the loaded model's weights and KV count as released before the new load (ModelSwap releases first). */
fun main() {
    val mib = 1L shl 20
    // The resident share (8 GB) never binds here, so the resident budget is available + 1 GiB and the boundaries are exact.
    val total = 16_000_000_000L
    val target = ModelDescriptor("llama", "Target", "Q4_K_M", listOf("text"), 131072, 2_600_000_000L,
        layers = 42, keyDimensions = 128, valueDimensions = 128, kvHeads = 2, streamLayout = null)
    val kv = target.kvBytes(AutomaticLimits.MINIMUM_CONTEXT, KvCacheMode.F16) ?: error("layout")
    val need = target.bytes + kv + RuntimeLimits.RUNTIME_MARGIN_BYTES
    // Resident when available + 1 GiB reaches the need; without streamed weights (no tensor table) a miss is a refusal.
    val threshold = need - ResidentBudget.RECLAIM_ALLOWANCE_BYTES
    fun manual(available: Long, loaded: AutomaticLimits.Loaded?) = runCatching {
        LoadPlanner.plan(target, KvCacheMode.F16, available, total, loaded, automatic = false, requestedContext = AutomaticLimits.MINIMUM_CONTEXT, streamingRequested = false)
    }
    fun automatic(available: Long, loaded: AutomaticLimits.Loaded?) = runCatching {
        LoadPlanner.plan(target, KvCacheMode.F16, available, total, loaded, automatic = true, requestedContext = AutomaticLimits.MINIMUM_CONTEXT, streamingRequested = false)
    }

    // What the loaded model releases: its KV when resident, plus its weights when another model replaces it.
    val other = AutomaticLimits.Loaded(sameModel = false, kvBytes = 64 * mib, cacheResident = true, weightsBytes = 1_000 * mib)
    check(other.releasedBytes == 1_064 * mib) { "other: ${other.releasedBytes}" }
    val reload = AutomaticLimits.Loaded(sameModel = true, kvBytes = 64 * mib, cacheResident = true, weightsBytes = 1_000 * mib)
    check(reload.releasedBytes == 1_064 * mib && reload.chargedWeights(target) == target.bytes) { "reload releases its weights and is charged them again: ${reload.releasedBytes}" }
    check(AutomaticLimits.Loaded(sameModel = false, kvBytes = 64 * mib, cacheResident = false, weightsBytes = 1_000 * mib).releasedBytes == 1_000 * mib) { "KV not resident" }

    // Without a loaded model the boundary is the threshold: allowed at it, refused one byte below.
    check(manual(threshold, null).isSuccess && manual(threshold - 1, null).isFailure) { "no-credit boundary" }
    // A different model loaded: the boundary moves down by exactly what it releases.
    val released = other.releasedBytes
    check(manual(threshold - released, other).isSuccess) { "switch allowed when released RAM covers the need" }
    val refused = manual(threshold - released - 1, other).exceptionOrNull()
    check(refused is IllegalStateException && refused.message!!.contains("released by unloading the current model")) { "switch refusal: $refused" }
    // Reloading the same model: its weights and KV are released and the weights are charged again: the boundary is the no-credit one minus what it frees.
    val freed = reload.releasedBytes
    check(manual(threshold - freed, reload).isSuccess && manual(threshold - freed - 1, reload).isFailure) { "reload boundary" }
    // Automatic presets plan the same boundary; their context choice is the minimum here.
    val automaticSwitch = automatic(threshold - released, other).getOrThrow()
    check(!automaticSwitch.streamed && automaticSwitch.context == AutomaticLimits.MINIMUM_CONTEXT) { "automatic switch: $automaticSwitch" }
    check(automatic(threshold - released - 1, other).isFailure) { "automatic switch refusal" }
    println("Switch credit checks passed: a different loaded model's weights and KV are released before the new plan")
}
