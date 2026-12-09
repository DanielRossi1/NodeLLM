package nodellm.core

import java.io.ByteArrayOutputStream
import java.io.File

/** Metadata array of strings (a tokenizer vocabulary or merges list) for [GgufTestFile]. */
data class StringArray(val items: List<String>)

/** Metadata array of i32 values (token types) for [GgufTestFile]. */
data class Int32Array(val items: List<Int>)

/** GGUF v3 writer for checks: scalar and array metadata, then a tensor table (names, shapes and types, no tensor data). */
object GgufTestFile {
    fun write(file: File, metadata: Map<String, Any>, tensors: List<TensorSpan>): File {
        val out = ByteArrayOutputStream()
        fun little(value: Long, bytes: Int) = repeat(bytes) { out.write((value ushr (it * 8)).toInt() and 255) }
        fun string(value: String) { val bytes = value.toByteArray(Charsets.UTF_8); little(bytes.size.toLong(), 8); out.write(bytes) }
        little(0x46554747L, 4); little(3, 4); little(tensors.size.toLong(), 8); little(metadata.size.toLong(), 8)
        for ((key, value) in metadata) {
            string(key)
            when (value) {
                is Boolean -> { little(7, 4); out.write(if (value) 1 else 0) }
                is Int -> { little(4, 4); little(value.toLong(), 4) }
                is Float -> { little(6, 4); little(java.lang.Float.floatToRawIntBits(value).toLong(), 4) }
                is String -> { little(8, 4); string(value) }
                is StringArray -> { little(9, 4); little(8, 4); little(value.items.size.toLong(), 8); value.items.forEach(::string) }
                is Int32Array -> { little(9, 4); little(5, 4); little(value.items.size.toLong(), 8); value.items.forEach { little(it.toLong(), 4) } }
                else -> error("Unsupported fixture value for $key")
            }
        }
        for (tensor in tensors) {
            string(tensor.name); little(tensor.dims.size.toLong(), 4); tensor.dims.forEach { little(it, 8) }
            little(tensor.type.toLong(), 4); little(0, 8)
        }
        file.writeBytes(out.toByteArray())
        return file
    }
}
