package nodellm.core

import java.io.File
import java.nio.file.Files
import java.util.UUID

fun main() {
    val descriptor=ModelDescriptor("llama","fixture","Q4_K_M",listOf("text"),32768,1000,layers=2,keyDimensions=64,valueDimensions=64,kvHeads=2)
    val expected=mapOf(KvCacheMode.F16 to 262144L,KvCacheMode.Q8_0 to 139264L,KvCacheMode.Q4_0 to 73728L)
    for((cache,bytes) in expected) {
        check(descriptor.kvBytes(128,cache)==bytes && descriptor.kvBytes(256,cache)==bytes)
        check(descriptor.kvBytes(257,cache)==2*bytes)
        val memory=ModelMemory.estimate(descriptor,256,1000+bytes+RuntimeLimits.RUNTIME_MARGIN_BYTES,true,cache)
        check(memory.fit=="LIKELY_FITS" && memory.maximumContextTokens==256 && memory.kvCache==cache)
        check(ModelMemory.estimate(descriptor,256,memory.estimatedRequiredBytes!!-1,true,cache).fit=="INSUFFICIENT")
    }
    check(descriptor.copy(keyDimensions=31).kvBytes(256,KvCacheMode.Q8_0)==null)
    check(descriptor.copy(architecture="unknown").kvBytes(256,KvCacheMode.Q4_0)==null)
    check(ModelMemory.estimate(descriptor.copy(architecture="unknown"),256,Long.MAX_VALUE,false).maximumContextTokens==null)
    check(descriptor.copy(layers=Long.MAX_VALUE).kvBytes(256,KvCacheMode.Q8_0)==null)
    val observed=ModelMemory.estimate(descriptor,256,RuntimeLimits.RUNTIME_MARGIN_BYTES+263144,true,observedWeights=2000)
    check(observed.measuredWeights && observed.weightsBytes==2000L && observed.fit=="INSUFFICIENT")
    val window=descriptor.copy(layers=4,slidingLayers=3,slidingWindow=1025)
    check(window.kvBytes(4096,KvCacheMode.Q8_0)==(4096L+3*1792)*272)
    val root=Files.createTempDirectory("kv-presets").toFile()
    try {
        val id=UUID.randomUUID().toString();val file=File(root,"$id.json")
        file.writeText("""{"contextSize":2048,"threads":4,"systemPrompt":"saved","generation":{"maximumTokens":512}}""")
        val store=ModelPresets(root);val old=store.get(id,ModelPreset());check(old.kvCache==KvCacheMode.F16 && old.systemPrompt=="saved")
        store.save(id,old.copy(kvCache=KvCacheMode.Q8_0));check(ModelPresets(root).get(id,ModelPreset()).kvCache==KvCacheMode.Q8_0)
        file.writeText(file.readText().replace("Q8_0","unsupported"))
        check(runCatching { store.get(id,ModelPreset()) }.exceptionOrNull() is ModelDataUnavailable)
    } finally { root.deleteRecursively() }
    println("KV cache checks passed: block overhead, padding, SWA, overflow, context ceiling, shapes, legacy/persisted presets")
}
