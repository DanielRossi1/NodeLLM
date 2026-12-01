package nodellm.core

import java.io.ByteArrayOutputStream
import java.io.File

/** Sliding-window metadata, window-aware KV estimate and the RAM guard for contexts above the legacy ceiling. */
fun main() {
    val root = File("build/long-context-tests").apply { deleteRecursively(); mkdirs() }
    val bytes = ByteArrayOutputStream()
    fun number(value: Long, count: Int) { repeat(count) { bytes.write((value shr (it * 8)).toInt() and 255) } }
    fun string(value: String) { val data = value.toByteArray(); number(data.size.toLong(), 8); bytes.write(data) }
    fun u32(key: String, value: Long) { string(key); number(4, 4); number(value, 4) }
    number(0x46554747, 4); number(3, 4); number(0, 8); number(8, 8)
    string("general.architecture"); number(8, 4); string("limite")
    u32("limite.block_count", 8); u32("limite.attention.head_count_kv", 2); u32("limite.attention.key_length", 128)
    u32("limite.attention.value_length", 128); u32("limite.attention.sliding_window", 1025)
    // Per-layer flags: six of eight layers use the sliding window.
    string("limite.attention.sliding_window_pattern"); number(9, 4); number(7, 4); number(8, 8)
    listOf(1, 1, 1, 0, 1, 1, 1, 0).forEach { bytes.write(it) }
    string("tokenizer.ggml.model"); number(8, 4); string("gpt2")
    val file = File(root, "limite.gguf").apply { writeBytes(bytes.toByteArray()) }
    val descriptor = ModelDescriptor.inspect(file)
    check(descriptor.slidingWindow == 1025L && descriptor.slidingLayers == 6L && descriptor.layers == 8L) { descriptor.toString() }
    // Same formula that matched llama.cpp on the real Limite GGUF (255 MiB at 16K): global layers × context,
    // sliding layers × (window + 512 padded to 256 = 1792 cells), 1 KiB per cell for 2 heads × (128 + 128) × F16.
    check(descriptor.kvBytes(16384) == (2L * 16384 + 6L * 1792) * 1024) { descriptor.kvBytes(16384).toString() }
    check(descriptor.kvBytes(1000) == 8L * 1024 * 1024) { "Context cells round up to 256, as in llama.cpp" }
    check(descriptor.copy(slidingLayers = 9).kvBytes(16384) == 8L * 16384 * 1024) { "Inconsistent counts fall back to the full cache" }
    val bad = bytes.toByteArray().also { it[it.size - 45] = 2 }  // last flag (44 bytes of tokenizer field follow) is neither 0 nor 1
    check(runCatching { ModelDescriptor.inspect(File(root, "bad.gguf").apply { writeBytes(bad) }) }.isFailure)

    val gib = 1L shl 30
    check(ModelMemory.allowsContext(descriptor.copy(architecture = "unknown"), RuntimeLimits.LEGACY_CONTEXT, 0)) { "Legacy ceiling unchanged" }
    check(!ModelMemory.allowsContext(descriptor.copy(architecture = "unknown"), 16384, 64 * gib)) { "Unknown estimate never goes beyond 8192" }
    val weights = descriptor.copy(bytes = 700L shl 20)
    check(ModelMemory.allowsContext(weights, 16384, 2 * gib) && !ModelMemory.allowsContext(weights, 16384, 1 * gib))
    // 32K with 1400 MiB free: windowed 700 + 74.5 + 512 fits, the full cache 700 + 256 + 512 does not.
    check(ModelMemory.allowsContext(weights, 32768, 1400L shl 20) && !ModelMemory.allowsContext(weights.copy(slidingLayers = null), 32768, 1400L shl 20)) { "Window-aware guard" }
    check(runCatching { ModelPreset(contextSize = RuntimeLimits.MAX_CONTEXT + 1).validate() }.isFailure && runCatching { ModelPreset(contextSize = 16384).validate() }.isSuccess)
    check(runCatching { SamplingSettings(maximumTokens = RuntimeLimits.MAX_OUTPUT) }.isSuccess && runCatching { SamplingSettings(maximumTokens = RuntimeLimits.MAX_CONTEXT) }.isFailure)
    check(runCatching { ClientSettings(maximumTokens = 2049).validate() }.isFailure) { "Client keys keep their 2048 limit" }
    root.deleteRecursively()
    println("Long context checks passed: sliding-window metadata, window-aware KV (llama.cpp formula), RAM guard above 8192, master ceilings, client limit unchanged")
}
