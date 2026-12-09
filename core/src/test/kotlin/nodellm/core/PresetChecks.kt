package nodellm.core

import java.io.File
import java.util.UUID

fun main() {
    val directory = File("build/preset-tests").apply { deleteRecursively(); mkdirs() }
    val store = ModelPresets(directory); val first = UUID.randomUUID().toString(); val second = UUID.randomUUID().toString()
    val defaults = ModelPreset(systemPrompt="Default")
    val preset = defaults.copy(threads=2,systemPrompt="Custom",generation=SamplingSettings(64,0.8,0.95,20,0.05,1.1,32,42))
    store.save(first,preset); check(ModelPresets(directory).get(first,defaults) == preset && store.get(second,defaults) == defaults)
    check(runCatching { store.save(first,preset.copy(contextSize=128,generation=SamplingSettings(128))) }.isFailure)
    check(store.get(first,defaults) == preset)
    check(runCatching { store.get("../escape",defaults) }.isFailure)
    check(runCatching { preset.copy(weightsInRam=true,streaming=true).validate() }.isFailure) { "weights in RAM excludes streaming" }
    check(runCatching { preset.copy(weightsInRam=true).validate() }.isSuccess && !defaults.weightsInRam)
    check(runCatching { SamplingSettings(seed=4294967295L) }.isFailure)
    check(runCatching { SamplingSettings(topK=-1) }.isFailure)
    check(runCatching { SamplingSettings(minP=Double.NaN) }.isFailure)
    check(SamplingSettings().topK == 0 && SamplingSettings().withSpeedTopK().topK == 96) { "speed top-k is opt-in, default stays 0" }
    check(SamplingSettings(topK=40).withSpeedTopK().topK == 40) { "an explicit top-k is never overridden by the speed preset" }
    check(runCatching { SamplingSettings(topP=Double.MIN_VALUE) }.isFailure)
    val implicit = preset.generation.defaultsFor(GenerationParameters(),emptySet(),32)
    check(implicit.maximumTokens == 32 && implicit.temperature == .8 && implicit.seed == 42L && implicit.topK == 20)
    val explicit = preset.generation.defaultsFor(GenerationParameters(128,.1,seed=null),setOf("maximumTokens","temperature","seed"),32)
    check(explicit.maximumTokens == 128 && explicit.temperature == .1 && explicit.seed == null)
    val descriptor = ModelDescriptor("llama","Fixture","Q4_K_M",listOf("text"),8192,10000,layers=2,keyDimensions=4,valueDimensions=4,kvHeads=2)
    val memory = ModelMemory.estimate(descriptor,128,1000,true)
    check(memory.fit == "INSUFFICIENT" && memory.assessment()["runtimeReserveBytes"] == RuntimeLimits.RUNTIME_MARGIN_BYTES)
    check(ModelMemory.estimate(descriptor,128,Long.MAX_VALUE,true).fit == "LIKELY_FITS")
    check(ModelMemory.estimate(descriptor.copy(architecture="unknown"),128,Long.MAX_VALUE,false).fit == "UNKNOWN")
    check(memory.kvBytes == 16384L && memory.estimatedBaseBytes == 26384L && memory.exceedsAvailable == true)
    check(ModelMemory.estimate(descriptor.copy(architecture="unknown"),128,1000,false).kvBytes == null)
    check(descriptor.copy(layers=Long.MAX_VALUE).kvBytes(128) == null && descriptor.kvBytes(0) == null)
    // Presets saved before automatic limits existed keep their explicit numbers; new ones round-trip the mode.
    val legacy = UUID.randomUUID().toString(); java.io.File(directory,"$legacy.json").writeText(com.google.gson.Gson().toJson(preset).replace(",\"automatic\":false",""))
    check(!java.io.File(directory,"$legacy.json").readText().contains("\"automatic\"") && !store.get(legacy,defaults).automatic)
    store.save(legacy,preset.copy(automatic=true)); check(ModelPresets(directory).get(legacy,defaults).automatic)
    store.remove(legacy); store.remove(first); check(store.get(first,defaults) == defaults)
    println("Preset checks passed: atomic restart persistence/isolation, strict bounds, implicit key quota clamp, explicit overrides, theoretical KV/overflow/unknown architecture, legacy manual and automatic mode")
}
