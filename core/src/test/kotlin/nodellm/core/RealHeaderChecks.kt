package nodellm.core

import java.io.File
import java.nio.file.Files

/** A header shaped like the real OLMoE file: vocabulary, merges and token types larger than the retained-array limit,
 *  then the tensor table. The reader must keep reading past the arrays and return the golden streamed layout. */
fun main() {
    val root = Files.createTempDirectory("real-header-checks").toFile()
    try {
        val vocabulary = List(50304) { "tok$it" + if (it % 7 == 0) "é" else "" }
        val metadata = ScalarGgufFixture.olmoeHeader + linkedMapOf<String, Any>(
            "tokenizer.ggml.tokens" to StringArray(vocabulary),
            "tokenizer.ggml.merges" to StringArray(List(50000) { "a$it b" }),
            "tokenizer.ggml.token_type" to Int32Array(List(50304) { 1 }),
            "general.alignment" to 32)
        val tensors = olmoeTensors()
        val file = GgufTestFile.write(File(root, "model-cd3e7ff9-5bc6-4418-829a-f487e183782b.gguf"), metadata, tensors)
        val data = GgufMetadata.read(file)
        check(data["vocabularySize"] == 50304L && data["unparsedKeys"] == null) { "vocabulary: ${data["vocabularySize"]} ${data["unparsedKeys"]}" }
        check((data["tensorStream"] as StreamAccumulator).finish(false) == StreamLayout.from(tensors)) { "tensor table lost after the arrays" }
        val descriptor = ModelDescriptor.inspect(file)
        check(descriptor.streamLayout == StreamLayout(142469120L, 244875264L, 302376960L, mixture = true, tensorBytes = 3943032832L)) { "${descriptor.streamLayout}" }
        check(descriptor.kvBytes(2048, KvCacheMode.F16) == 256L shl 20) { "KV ${descriptor.kvBytes(2048, KvCacheMode.F16)}" }
        // An unsupported tensor type leaves the layout unknown: the streamed refusal says why instead of only "metadata".
        val unknownType = tensors.map { if (it.name == "blk.0.attn_q.weight") TensorSpan(it.name, 99, it.dims) else it }
        val unknown = ModelDescriptor.inspect(GgufTestFile.write(File(root, "unknown-type.gguf"), ScalarGgufFixture.olmoeHeader, unknownType))
        check(unknown.streamLayout == null) { "unknown type must leave the layout unknown" }
        val refusal = runCatching { LoadPlanner.plan(unknown, KvCacheMode.F16, 300L shl 20, 600L shl 20, null, false, 2048, false) }
        check(refusal.exceptionOrNull()?.message?.contains("no streamable layout") == true) { "${refusal.exceptionOrNull()}" }
        println("Real header checks passed: vocabulary and merges arrays skipped, tensor table and streamed layout read, unknown layout explained")
    } finally { root.deleteRecursively() }
}
