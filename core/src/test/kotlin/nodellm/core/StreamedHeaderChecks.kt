package nodellm.core

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

/** Header read through a byte source (remote blocks) matches the file read, with a large vocabulary like Qwen3.5 (248k tokens,
 *  full-attention every 4th layer). Synthetic metadata only: no weights. */
fun main() {
    val root = Files.createTempDirectory("streamed-header-checks").toFile()
    try {
        val vocabulary = 248_320
        val metadata = linkedMapOf<String, Any>("general.architecture" to "qwen35", "general.name" to "Synthetic Qwen3.5 4B",
            "general.file_type" to 15, "qwen35.block_count" to 32, "qwen35.context_length" to 262144, "qwen35.embedding_length" to 2560,
            "qwen35.attention.head_count" to 16, "qwen35.attention.head_count_kv" to 4, "qwen35.attention.key_length" to 256,
            "qwen35.attention.value_length" to 256, "qwen35.ssm.conv_kernel" to 4, "qwen35.ssm.state_size" to 128,
            "qwen35.ssm.group_count" to 16, "qwen35.ssm.time_step_rank" to 32, "qwen35.ssm.inner_size" to 4096,
            "qwen35.full_attention_interval" to 4, "tokenizer.ggml.model" to "gpt2",
            "tokenizer.ggml.tokens" to StringArray(List(vocabulary) { "tok$it" }),
            "tokenizer.ggml.merges" to StringArray(List(vocabulary) { "a$it b" }),
            "tokenizer.ggml.token_type" to Int32Array(List(vocabulary) { 1 }))
        val tensors = listOf(TensorSpan("token_embd.weight", 15, listOf(2560L, vocabulary.toLong())), TensorSpan("blk.3.attn_q.weight", 15, listOf(2560L, 4096L)))
        val file = GgufTestFile.write(File(root, "synthetic-qwen35.gguf"), metadata, tensors)
        val size = file.length()
        var served = 0L; var reads = 0
        val source = object : GgufByteSource {
            private val inner = FileGgufSource(RandomAccessFile(file, "r"))
            override val length: Long get() = inner.length
            override fun readAt(position: Long, target: ByteArray, offset: Int, count: Int): Int {
                reads++; return inner.readAt(position, target, offset, count).also { if (it > 0) served += it }
            }
        }
        val fromSource = ModelDescriptor.inspect(source)
        val fromFile = ModelDescriptor.inspect(file)
        check(fromSource == fromFile) { "source and file descriptors differ: $fromSource vs $fromFile" }
        check(GgufMetadata.read(file)["vocabularySize"] == vocabulary.toLong()) { "vocabulary lost behind the large arrays" }
        check(fromSource.layers == 32L && fromSource.kvHeads == 4L && fromSource.keyDimensions == 256L) { "layout $fromSource" }
        // Full-attention layers are every fourth layer: 8 of 32 keep KV; the other 24 are recurrent with one F32 state each.
        check(fromSource.hybrid?.recurrentLayers == 24L) { "recurrent layers: ${fromSource.hybrid}" }
        val state = fromSource.hybrid!!.stateBytes
        check(state == (3L * (4096 + 2 * 16 * 128) + 128L * 4096) * 4 * 24) { "state bytes $state" }
        val kv = fromSource.kvBytes(2048, KvCacheMode.F16)
        check(kv == (8L * 4 * (256 + 256) * 2 * 2048) + state * (1 + RuntimeLimits.RECURRENT_SNAPSHOTS)) { "KV at 2048 tokens: $kv" }
        check(served <= size && served > 0 && reads > 0) { "served $served of $size in $reads reads" }
        // A source that ends early is an error, never a partial descriptor.
        val truncated = object : GgufByteSource {
            override val length: Long = size
            override fun readAt(position: Long, target: ByteArray, offset: Int, count: Int): Int = if (position > 1_000_000) -1 else source.readAt(position, target, offset, count)
        }
        check(runCatching { ModelDescriptor.inspect(truncated) }.isFailure) { "a truncated source must fail" }
        println("Streamed header checks passed: 248k-token vocabulary read through a byte source; qwen35 KV from 8 full layers and 24 recurrent states")
    } finally { root.deleteRecursively() }
}
