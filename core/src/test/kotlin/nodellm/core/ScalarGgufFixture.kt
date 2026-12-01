package nodellm.core

import java.io.ByteArrayOutputStream
import java.io.File

/** GGUF v3 header with scalar metadata only (u32, f32, string); no tensors or vocabulary, so it stays a few hundred bytes. */
object ScalarGgufFixture {
    /** The metadata keys of the OLMoE 1B 7B 0924 Instruct header read on the phone (22-23 Nov): no key_length or value_length. */
    val olmoeHeader: Map<String, Any> = linkedMapOf("general.architecture" to "olmoe", "general.name" to "OLMoE 1B 7B 0924 Instruct",
        "general.file_type" to 2, "olmoe.block_count" to 16, "olmoe.context_length" to 4096, "olmoe.embedding_length" to 2048,
        "olmoe.feed_forward_length" to 1024, "olmoe.attention.head_count" to 16, "olmoe.attention.head_count_kv" to 16,
        "olmoe.expert_count" to 64, "olmoe.expert_used_count" to 8, "olmoe.rope.freq_base" to 10000f, "tokenizer.ggml.model" to "gpt2")

    fun write(file: File, fields: Map<String, Any>): File {
        val out = ByteArrayOutputStream()
        fun little(value: Long, bytes: Int) = repeat(bytes) { out.write((value ushr (it * 8)).toInt() and 255) }
        fun string(value: String) { val bytes = value.toByteArray(Charsets.UTF_8); little(bytes.size.toLong(), 8); out.write(bytes) }
        little(0x46554747L, 4); little(3, 4); little(0, 8); little(fields.size.toLong(), 8)
        for ((key, value) in fields) {
            string(key)
            when (value) {
                is Int -> { little(4, 4); little(value.toLong(), 4) }
                is Float -> { little(6, 4); little(java.lang.Float.floatToRawIntBits(value).toLong(), 4) }
                is String -> { little(8, 4); string(value) }
                else -> error("Unsupported fixture value for $key")
            }
        }
        check(file.createNewFile()) { "Fixture already exists" }
        file.writeBytes(out.toByteArray())
        return file
    }
}
