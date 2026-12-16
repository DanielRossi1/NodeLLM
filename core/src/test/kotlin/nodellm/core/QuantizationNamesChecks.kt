package nodellm.core

import com.google.gson.Gson
import java.io.File
import java.nio.file.Files
import java.util.UUID

/** Quantisation labels from the llama.cpp enums: file type first, dominant weight tensor type as the fallback, else honest. */
fun main() {
    fun tensors(vararg specs: Triple<String, Int, List<Long>>) = StreamAccumulator().also { acc ->
        specs.forEach { (name, type, dims) -> acc.add(TensorSpan(name, type, dims)) }
    }
    fun label(fields: Map<String, Any>, stream: StreamAccumulator?): String = ModelDescriptor.fromMetadata(
        fields + (stream?.let { mapOf("tensorStream" to it) } ?: emptyMap()), 1L).quantization

    // Ternary-Bonsai-2-4B-Q2_0 on the phone: general.file_type 41 is LLAMA_FTYPE_MOSTLY_Q2_0 (llama.h), not a guess.
    check(QuantizationNames.fileTypeName(41) == "Q2_0") { "ftype 41: ${QuantizationNames.fileTypeName(41)}" }
    check(label(mapOf("general.file_type" to 41L), null) == "Q2_0")
    check(QuantizationNames.fileTypeName(40) == "Q1_0" && QuantizationNames.fileTypeName(39) == "NVFP4") { "new ftypes" }
    check(QuantizationNames.fileTypeName(15) == "Q4_K_M" && QuantizationNames.fileTypeName(32) == "BF16") { "existing names" }
    // Retired ftypes (4-6, 33-35) and unassigned values stay unknown instead of guessed.
    for (retired in listOf(4, 5, 6, 33, 34, 35, 42, 99)) check(QuantizationNames.fileTypeName(retired) == null) { "ftype $retired" }
    // ggml tensor types: the file type 41 and its tensor type 42 agree on Q2_0 as in ggml.h / llama-model-loader.cpp.
    check(QuantizationNames.tensorTypeName(42) == "Q2_0" && QuantizationNames.tensorTypeName(12) == "Q4_K")
    check(QuantizationNames.tensorTypeName(31) == null && QuantizationNames.tensorTypeName(43) == null)

    // Fallback: no declared file type, so the dominant weight tensor type (most elements of 2+ dimensions) names it.
    val ternary = tensors(Triple("blk.0.attn_q.weight", 42, listOf(2560L, 2560L)), Triple("blk.0.attn_norm.weight", 0, listOf(2560L)))
    check(label(emptyMap(), ternary) == "Q2_0") { "tensor fallback: ${label(emptyMap(), ternary)}" }
    val mixed = tensors(Triple("token_embd.weight", 8, listOf(32L, 32L)), Triple("blk.0.ffn_up.weight", 12, listOf(4096L, 4096L)))
    check(label(emptyMap(), mixed) == "Q4_K") { "dominant by elements: ${label(emptyMap(), mixed)}" }
    // An unknown declared type does not hide a usable tensor table.
    check(label(mapOf("general.file_type" to 99L), ternary) == "Q2_0") { "unknown ftype with tensors" }
    // A known file type wins over a different dominant tensor type.
    check(label(mapOf("general.file_type" to 15L), ternary) == "Q4_K_M") { "declared type must win" }

    // Honest labels when nothing usable is declared.
    check(label(mapOf("general.file_type" to 99L), null) == "Unknown quantisation (type 99)") { "unknown ftype label" }
    check(label(emptyMap(), null) == "Unknown quantisation") { "absent label" }
    check(label(emptyMap(), tensors(Triple("norm.weight", 0, listOf(64L)))) == "Unknown quantisation") { "1-D tensors are not weights" }
    check(label(emptyMap(), tensors(Triple("w.weight", 42, listOf(Long.MAX_VALUE, 4L)))) == "Unknown quantisation") { "overflowing shape left out" }

    // Existing library records saved with descriptor version 10 ("GGUF type 41") are read again and relabelled.
    check(ModelRegistry.DESCRIPTOR_VERSION >= 11) { "descriptor version must advance with the label table" }
    val root = Files.createTempDirectory("quantization-checks").toFile()
    try {
        val name = "model-${UUID.randomUUID()}.gguf"
        val weights = ScalarGgufFixture.write(File(root, name), ScalarGgufFixture.olmoeHeader + ("general.file_type" to 41))
        val stale = LocalModel(UUID.randomUUID().toString(), name, "Ternary", weights.length(), "0".repeat(64),
            ModelDescriptor("olmoe", "Ternary", "GGUF type 41", listOf("text"), 4096, weights.length(), layers = 16), 0, descriptorVersion = 10)
        val library = File(root, "library.json")
        library.writeText(Gson().toJson(listOf(stale)))
        val refreshed = ModelRegistry(root).list().single()
        check(refreshed.id == stale.id && refreshed.descriptor.quantization == "Q2_0") { "stale label kept: ${refreshed.descriptor.quantization}" }
        check(refreshed.descriptorVersion == ModelRegistry.DESCRIPTOR_VERSION && refreshed.descriptor.architecture == "olmoe") { "$refreshed" }
    } finally { root.deleteRecursively() }
    println("Quantization name checks passed: llama.h file types, ggml tensor fallback, honest unknown labels, library refresh")
}
