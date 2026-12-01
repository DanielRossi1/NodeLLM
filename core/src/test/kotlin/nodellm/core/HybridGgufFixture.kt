package nodellm.core

import java.io.ByteArrayOutputStream
import java.io.File

/** Typed, tiny GGUF-v3 metadata fixtures; no vocabulary, tensors or weights. */
object HybridGgufFixture {
    data class Value(val type: Int, val data: Any)
    fun u32(value: Long) = Value(4, value)
    fun mask(values: List<Boolean>) = Value(9, 7 to values)
    val common = listOf("block_count", "embedding_length", "context_length", "attention.head_count",
        "attention.head_count_kv", "attention.key_length", "attention.value_length")
    private fun ByteArrayOutputStream.little(value: Long, bytes: Int) {
        repeat(bytes) { write((value ushr (it * 8)).toInt() and 255) }
    }
    private fun ByteArrayOutputStream.string(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        little(bytes.size.toLong(), 8); write(bytes)
    }
    private fun ByteArrayOutputStream.value(value: Value) {
        when (value.type) {
            4 -> { val data = value.data as Long; require(data in 0..0xffffffffL); little(data, 4) }
            6 -> little(java.lang.Float.floatToRawIntBits(value.data as Float).toLong(), 4)
            7 -> write(if (value.data == true) 1 else 0)
            8 -> string(value.data as String)
            10 -> little(value.data as Long, 8)
            9 -> {
                val (type, data) = value.data as Pair<*, *>
                val items = data as List<*>
                little((type as Int).toLong(), 4); little(items.size.toLong(), 8)
                items.forEach { value(Value(type, it!!)) }
            }
            else -> error("Unsupported fixture wire type")
        }
    }
    fun write(directory: File, name: String, changes: Map<String, Value> = emptyMap(), absent: Set<String> = emptySet()): File {
        val fields = linkedMapOf("general.architecture" to Value(8, "qwen35"))
        val sizes = linkedMapOf("block_count" to 24L, "embedding_length" to 1024L, "context_length" to 262144L,
            "attention.head_count" to 4L, "attention.head_count_kv" to 2L, "attention.key_length" to 256L,
            "attention.value_length" to 256L, "full_attention_interval" to 4L, "ssm.conv_kernel" to 4L,
            "ssm.inner_size" to 2048L, "ssm.state_size" to 128L, "ssm.group_count" to 16L)
        sizes.forEach { (key, value) -> fields["qwen35.$key"] = u32(value) }
        changes.forEach { (key, value) -> fields["qwen35.$key"] = value }
        absent.forEach { fields.remove("qwen35.$it") }
        val bytes = ByteArrayOutputStream().apply {
            little(0x46554747L, 4); little(3, 4); little(0, 8); little(fields.size.toLong(), 8)
            fields.forEach { (key, data) -> string(key); little(data.type.toLong(), 4); value(data) }
        }.toByteArray()
        return File(directory, "$name.gguf").also { check(it.createNewFile()); it.writeBytes(bytes) }
    }
}
