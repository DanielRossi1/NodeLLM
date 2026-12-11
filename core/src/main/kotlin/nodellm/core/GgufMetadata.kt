package nodellm.core

import java.io.File
import java.io.RandomAccessFile

/** Bounded header inspection: no weight tensors or vocabulary arrays are retained. */
object GgufMetadata {
    fun read(file: File): Map<String, Any> = RandomAccessFile(file, "r").use { read(FileGgufSource(it)) }

    /** Same walk over any [GgufByteSource]; a remote source fetches only the bytes the walk reaches. */
    fun read(source: GgufByteSource): Map<String, Any> = run {
        val reader = Header(GgufHeaderInput(source))
        require(reader.uint() == 0x46554747L && reader.uint() == 3L) { "GGUF version 3 is required" }
        val tensors = reader.count(100_000); val count = reader.count(4096)
        val result = linkedMapOf<String, Any>("tensorCount" to tensors)
        val seen = mutableSetOf<String>(); val wire = linkedMapOf<String, Int>()
        repeat(count.toInt()) {
            val name = reader.string(256)
            require(seen.add(name)) { "Duplicate GGUF metadata" }
            val selected = name in setOf("general.architecture", "general.name", "general.file_type", "general.license",
                "tokenizer.ggml.model", "tokenizer.chat_template", "clip.has_vision_encoder", "clip.has_audio_encoder",
                "clip.vision.projection_dim", "clip.projector_type") ||
                name.endsWith(".block_count") || name.endsWith(".embedding_length") || name.endsWith(".context_length") ||
                name.contains(".attention.head_count") || name.endsWith(".attention.key_length") || name.endsWith(".attention.value_length") ||
                name.endsWith(".attention.key_length_swa") || name.endsWith(".attention.value_length_swa") ||
                name.endsWith(".attention.key_length_mla") || name.endsWith(".attention.value_length_mla") ||
                name.endsWith(".attention.kv_lora_rank") ||
                name.endsWith(".attention.sliding_window") || name.endsWith(".attention.sliding_window_pattern") ||
                name.endsWith(".full_attention_interval") || name.endsWith(".attention.recurrent_layers") ||
                name.endsWith(".nextn_predict_layers") || name.endsWith(".num_loops") || name.contains(".ssm.")
            val type = reader.uint().toInt(); if (selected) wire[name] = type // Wire type: a consumer can require llama.cpp's exact type.
            if (name == "tokenizer.ggml.tokens") require(type == 9)
            val value = reader.value(type, selected)
            if (selected && value != null) result[name] = value
            // A selected key whose type cannot be kept is recorded, so a consumer can refuse instead of assuming a default.
            if (selected && value == null) result["unparsedKeys"] = (result["unparsedKeys"] as? Set<*> ?: emptySet<Any>()) + name
            if (name == "tokenizer.ggml.tokens") result["vocabularySize"] = reader.lastArrayCount
        }
        result["wireTypes"] = wire
        val stream = StreamAccumulator(); repeat(tensors.toInt()) { stream.add(reader.tensorInfo()) } // aggregated as parsed: the table is never retained
        result["tensorStream"] = stream
        result
    }
    private const val MAX_RETAINED_ARRAY = 4096L
    private class Header(private val file: GgufHeaderInput) {
        var lastArrayCount = 0L; private set
        private fun guard(bytes: Long) {
            require(bytes >= 0 && Math.addExact(file.filePointer, bytes) <= minOf(file.length(), 64L * 1024 * 1024)) { "GGUF header is truncated or exceeds the limit" }
        }
        fun uint(): Long { guard(4); return Integer.reverseBytes(file.readInt()).toLong() and 0xffffffffL }
        /** One tensor-table entry: name, dimensions, ggml type; the data offset is read and not kept. */
        fun tensorInfo(): TensorSpan {
            val name = string(256)
            val rank = uint().toInt(); require(rank in 1..4) { "GGUF tensor rank is invalid" }
            val dims = List(rank) { count(Long.MAX_VALUE) }
            val type = uint().toInt()
            count(Long.MAX_VALUE)
            return TensorSpan(name, type, dims)
        }
        fun count(maximum: Long): Long { guard(8); return java.lang.Long.reverseBytes(file.readLong()).also { require(it in 0..maximum) } }
        private fun skip(bytes: Long) { guard(bytes); file.seek(file.filePointer + bytes) }
        fun string(maximum: Long): String {
            val count = count(maximum); guard(count)
            val bytes = ByteArray(count.toInt()).also(file::readFully)
            return Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        }
        fun value(type: Int, retain: Boolean): Any? {
            if (type == 8) {
                if (retain) return string(65_536)
                skip(count(1_048_576)); return null
            }
            if (type == 9) {
                val element = uint().toInt(); val count = count(2_000_000); lastArrayCount = count
                require(element != 9 && element in 0..12) { "Invalid GGUF array type" }
                if (element == 8) repeat(count.toInt()) { value(8, false) }
                else if (retain && element == 7 && count <= MAX_RETAINED_ARRAY) {
                    // Per-layer flags (sliding window, recurrent layers) are kept whole; they are small.
                    guard(count); return List(count.toInt()) { file.readUnsignedByte().also { flag -> require(flag in 0..1) } == 1 }
                }
                else if (retain && (element == 4 || element == 5) && count <= MAX_RETAINED_ARRAY) {
                    // Per-layer head counts and widths: llama.cpp reads them as arrays of one value per layer.
                    guard(count * 4); return List(count.toInt()) { if (element == 4) uint() else Integer.reverseBytes(file.readInt()).toLong() }
                }
                else skip(Math.multiplyExact(count, size(element).toLong()))
                return null
            }
            guard(size(type).toLong())
            val result: Any = when (type) {
                0 -> file.readUnsignedByte(); 1 -> file.readByte().toInt()
                2 -> java.lang.Short.reverseBytes(file.readShort()).toInt() and 65535
                3 -> java.lang.Short.reverseBytes(file.readShort()).toInt()
                4 -> uint(); 5 -> Integer.reverseBytes(file.readInt())
                6 -> java.lang.Float.intBitsToFloat(Integer.reverseBytes(file.readInt()))
                7 -> file.readUnsignedByte().also { require(it in 0..1) } == 1
                10, 11 -> java.lang.Long.reverseBytes(file.readLong())
                12 -> java.lang.Double.longBitsToDouble(java.lang.Long.reverseBytes(file.readLong()))
                else -> error("Invalid GGUF type")
            }
            return result.takeIf { retain }
        }
        private fun size(type: Int): Int = when (type) {
            0, 1, 7 -> 1; 2, 3 -> 2; 4, 5, 6 -> 4; 10, 11, 12 -> 8
            else -> throw IllegalArgumentException("Invalid GGUF type")
        }
    }
}
