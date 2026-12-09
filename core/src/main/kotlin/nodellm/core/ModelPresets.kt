package nodellm.core

import com.google.gson.Gson
import java.io.File
import java.util.UUID

/** [automatic]: context and output are computed from free RAM at each load ([AutomaticLimits]); presets saved
 *  before the field existed read as false and keep their explicit values.
 *  [streaming]: weights stay memory-mapped from storage (master-only; applied at the next load).
 *  [automaticThreads]: decode threads come from the discovered CPU clusters ([ThreadPlanning]); [threads] then only seeds the editor.
 *  [batchThreads] 0 means the same count as decode. Presets saved before these fields keep their explicit [threads].
 *  [batchSize]/[microBatchSize] 0 means automatic ([BatchPlanning]); applied at the next load.
 *  [weightsInRam]: advanced master option for resident loads: weights are read into anonymous RAM instead of mapped from the
 *  file (llama use_mmap off). Applied at the next load; never combined with [streaming], which always maps the file.
 *  [kvValueCache]: master opt-in for an asymmetric V cache (K = [kvCache]); null keeps K and V equal as before. */
data class ModelPreset(val contextSize: Int = 2048, val threads: Int = 1, val systemPrompt: String = "",
                       val generation: SamplingSettings = SamplingSettings(), val kvCache: KvCacheMode = KvCacheMode.F16,
                       val automatic: Boolean = false, val streaming: Boolean = false,
                       val automaticThreads: Boolean = false, val batchThreads: Int = 0,
                       val batchSize: Int = 0, val microBatchSize: Int = 0, val weightsInRam: Boolean = false,
                       val kvValueCache: KvCacheMode? = null) {
    /** The K and V cache modes of a load; equal unless [kvValueCache] is set. */
    val kvFormat: KvFormat get() = KvFormat.of(kvCache, kvValueCache)
    fun validate() {
        require(contextSize in 128..RuntimeLimits.MAX_CONTEXT && threads in 1..32 && systemPrompt.length <= 8000 && '\u0000' !in systemPrompt)
        require(generation.maximumTokens < contextSize) { "Output limit must be smaller than context" }
        requireNotNull(kvCache) { "Invalid KV cache format" }
        require(batchThreads in 0..32) { "Invalid prompt thread count" }
        require(!(weightsInRam && streaming)) { "Weights in RAM and storage streaming cannot be used together" }
        BatchPlanning.resolve(batchSize, microBatchSize, streaming)
        generation.applyTo(GenerationParameters())
    }

    /** Batch sizes for a load that actually runs [streamedLoad]: the planner may stream a preset saved as resident (LoadPlanner). */
    fun batchFor(streamedLoad: Boolean): BatchSettings = BatchPlanning.resolve(batchSize, microBatchSize, streamedLoad)
}

/** Atomic per-model configuration; the caller supplies platform defaults for unconfigured models. */
class ModelPresets(private val directory: File) {
    private val gson = Gson()
    private fun file(id: String): File { UUID.fromString(id); return File(directory,"$id.json") }
    @Synchronized fun contains(id: String) = file(id).exists()
    @Synchronized fun get(id: String, fallback: ModelPreset): ModelPreset {
        val file = file(id)
        if (!file.exists()) return fallback.also { it.validate() }
        return ModelData.read(file,ModelDataResource.PRESET,65_536) { text ->
            val preset=gson.fromJson(text,ModelPreset::class.java)
            require(preset!=null);preset.also { it.validate() }
        }
    }
    @Synchronized fun save(id: String, preset: ModelPreset) {
        val file = file(id); preset.validate()
        val bytes = gson.toJson(preset).toByteArray(); require(bytes.size <= 65_536)
        check(directory.isDirectory || directory.mkdirs())
        val partial = File(directory,"$id.partial")
        java.io.FileOutputStream(partial).use { it.write(bytes); it.fd.sync() }
        check(partial.renameTo(file)) { "Could not save the preset" }
    }
    @Synchronized fun remove(id: String) { val file = file(id); check(!file.exists() || file.delete()) }
}
