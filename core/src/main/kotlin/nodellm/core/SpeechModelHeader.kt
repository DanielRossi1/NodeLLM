package nodellm.core

import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonSerializationContext
import com.google.gson.JsonSerializer
import com.google.gson.annotations.JsonAdapter
import java.lang.reflect.Type
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Hyperparameters of a whisper.cpp model file (ggml `.bin`, not GGUF). Layout as read by whisper.cpp
 * (`whisper_model_load` in src/whisper.cpp, pinned v1.9.6): uint32 magic GGML_FILE_MAGIC ("ggml", little endian), then eleven
 * little-endian int32 values in this order: n_vocab, n_audio_ctx, n_audio_state, n_audio_head, n_audio_layer, n_text_ctx,
 * n_text_state, n_text_head, n_text_layer, n_mels, ftype. The mel filters and vocabulary follow; they are not needed here.
 * The ftype is stored as qnt_version * 1000 + ggml_ftype; only the ggml_ftype part names the weight quantization.
 */
@JsonAdapter(SpeechModelHeaderJson::class)
data class SpeechModelHeader(
    val vocabularySize: Int, val audioContext: Int, val audioState: Int, val audioHeads: Int, val audioLayers: Int,
    val textContext: Int, val textState: Int, val textHeads: Int, val textLayers: Int, val melBins: Int, val fileType: Int,
) {
    /** whisper.cpp: a vocabulary of 51865 or more tokens carries the language tokens (English-only models have 51864). */
    val multilingual: Boolean get() = vocabularySize >= MULTILINGUAL_VOCABULARY

    /** Weight quantization label (ggml_ftype with the quantization-version factor removed). */
    val quantization: String get() = QuantizationNames.label(fileType % QNT_VERSION_FACTOR, null)

    companion object {
        /** GGML_FILE_MAGIC: the bytes 6c 6d 67 67 ("lmgg") in a little-endian file read as the uint32 "ggml". */
        const val MAGIC = 0x67676d6c
        const val HEADER_BYTES = 48
        const val MULTILINGUAL_VOCABULARY = 51865
        const val QNT_VERSION_FACTOR = 1000
        private const val MAX_LAYERS = 64
        private const val MAX_STATE = 8192
        private const val MAX_CONTEXT = 8192
        private const val MAX_HEADS = 256

        /** True when the first four bytes of a file are the ggml magic. */
        fun hasMagic(head: ByteArray): Boolean = head.size >= 4 && ByteBuffer.wrap(head, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int == MAGIC

        /** Parses the first [HEADER_BYTES] bytes; rejects a non-ggml file or values outside whisper.cpp's model shapes. */
        fun parse(head: ByteArray): SpeechModelHeader {
            require(head.size >= HEADER_BYTES && hasMagic(head)) { "This file is not a whisper.cpp ggml model" }
            val values = ByteBuffer.wrap(head, 4, HEADER_BYTES - 4).order(ByteOrder.LITTLE_ENDIAN)
            val fields = IntArray(11) { values.int }
            val header = SpeechModelHeader(fields[0], fields[1], fields[2], fields[3], fields[4], fields[5], fields[6], fields[7],
                fields[8], fields[9], fields[10])
            header.validate()
            return header
        }

        /** Reads the header from any byte source (a local file or a remote range). */
        fun read(source: GgufByteSource): SpeechModelHeader {
            val head = ByteArray(HEADER_BYTES)
            var filled = 0
            while (filled < HEADER_BYTES) {
                val count = source.readAt(filled.toLong(), head, filled, HEADER_BYTES - filled)
                require(count > 0) { "The speech model file is truncated before its header ends" }
                filled += count
            }
            return parse(head)
        }

        private fun SpeechModelHeader.validate() {
            require(vocabularySize in 1000..200_000) { "Unexpected whisper vocabulary size" }
            require(audioContext in 1..MAX_CONTEXT && textContext in 1..MAX_CONTEXT) { "Unexpected whisper context size" }
            require(audioState in 1..MAX_STATE && audioState == textState) { "Unexpected whisper state width" }
            require(audioHeads in 1..MAX_HEADS && textHeads in 1..MAX_HEADS) { "Unexpected whisper attention heads" }
            require(audioLayers in 1..MAX_LAYERS && textLayers in 1..MAX_LAYERS) { "Unexpected whisper layer count" }
            require(melBins == 80 || melBins == 128) { "Unexpected whisper mel bin count" }
            require(fileType >= 0 && fileType % QNT_VERSION_FACTOR in 0..41) { "Unknown whisper weight type" }
        }
    }
}

/**
 * JSON form of [SpeechModelHeader]: the stored header fields plus the derived `multilingual` and `quantization` values, which Gson
 * would otherwise drop because they are computed properties. Reading uses the stored fields only, so a registry entry written before
 * these values were exposed (registry v12) reports the right language capability without a re-download.
 */
internal class SpeechModelHeaderJson : JsonSerializer<SpeechModelHeader>, JsonDeserializer<SpeechModelHeader> {
    override fun serialize(src: SpeechModelHeader, type: Type, context: JsonSerializationContext): JsonElement = JsonObject().apply {
        FIELDS.forEach { (name, read) -> addProperty(name, read(src)) }
        addProperty("multilingual", src.multilingual)
        addProperty("quantization", src.quantization)
    }

    override fun deserialize(json: JsonElement, type: Type, context: JsonDeserializationContext): SpeechModelHeader {
        val values = json.asJsonObject
        fun int(name: String): Int = values.get(name)?.asInt ?: throw com.google.gson.JsonParseException("Missing speech header field $name")
        return SpeechModelHeader(int("vocabularySize"), int("audioContext"), int("audioState"), int("audioHeads"), int("audioLayers"),
            int("textContext"), int("textState"), int("textHeads"), int("textLayers"), int("melBins"), int("fileType"))
    }

    private companion object {
        val FIELDS: List<Pair<String, (SpeechModelHeader) -> Int>> = listOf(
            "vocabularySize" to { h -> h.vocabularySize }, "audioContext" to { h -> h.audioContext }, "audioState" to { h -> h.audioState },
            "audioHeads" to { h -> h.audioHeads }, "audioLayers" to { h -> h.audioLayers }, "textContext" to { h -> h.textContext },
            "textState" to { h -> h.textState }, "textHeads" to { h -> h.textHeads }, "textLayers" to { h -> h.textLayers },
            "melBins" to { h -> h.melBins }, "fileType" to { h -> h.fileType })
    }
}
