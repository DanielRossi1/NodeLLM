package nodellm.android

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import nodellm.core.TensorSpan

object ContextGgufFixture {
    private fun ByteArrayOutputStream.little(value: Long, count: Int) {
        repeat(count) { write((value ushr (it * 8)).toInt() and 255) }
    }
    private fun ByteArrayOutputStream.string(value: String) {
        val raw = value.toByteArray(Charsets.UTF_8)
        little(raw.size.toLong(), 8); write(raw)
    }
    fun write(file: File, context: Long) = write(file, mapOf("context_length" to context, "block_count" to 8L,
        "embedding_length" to 256L, "attention.head_count" to 4L, "attention.head_count_kv" to 2L))

    /**
     * Header-only llama GGUF with [numbers] under `llama.*`; [bytes] extends the file (sparse) to the real weight size.
     * [tensors] are written as a tensor table (sizes only) so streamed layouts can be read; no tensor data is written.
     */
    fun write(file: File, numbers: Map<String, Long>, bytes: Long? = null, tensors: List<TensorSpan> = emptyList()) {
        val header = ByteArrayOutputStream().apply {
            little(0x46554747, 4); little(3, 4); little(tensors.size.toLong(), 8); little((numbers.size + 1).toLong(), 8)
            string("general.architecture"); little(8, 4); string("llama")
            for ((name, value) in numbers) { string("llama.$name"); little(4, 4); little(value, 4) }
            for (tensor in tensors) {
                string(tensor.name); little(tensor.dims.size.toLong(), 4); tensor.dims.forEach { little(it, 8) }
                little(tensor.type.toLong(), 4); little(0, 8)
            }
        }.toByteArray()
        check(file.createNewFile()); file.writeBytes(header)
        if (bytes != null) RandomAccessFile(file, "rw").use { it.setLength(bytes) }
    }
}
