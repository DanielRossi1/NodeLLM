package nodellm.core

import java.io.File

data class ModelDescriptor(val architecture: String?, val name: String?, val quantization: String,
                           val declaredInputs: List<String>, val contextLength: Long?, val bytes: Long,
                           val metadataSource: String = "GGUF header", val tokenizer: String? = null,
                           val layers: Long? = null, val keyDimensions: Long? = null, val valueDimensions: Long? = null,
                           val kvHeads: Long? = null, val slidingWindow: Long? = null, val slidingLayers: Long? = null,
                           /** Header-derived runtime estimate only; never accepted from registry or client JSON. */
                           @Transient val hybrid: HybridLayout? = null,
                           /** Width of window layers when they differ from the full layers (null: same widths). */
                           val windowKv: KvClass? = null,
                           /** MLA: the cache keeps only the latent key, no V tensor. */
                           val keyOnlyCache: Boolean = false,
                           /** Weights RAM of a streamed load from the tensor table; null when the table is not readable. */
                           val streamLayout: StreamLayout? = null,
                           /** Text models: width of the embeddings; a projector's output width must equal it (see [ProjectorCompatibility]). */
                           val embeddingLength: Long? = null,
                           /** Projector (clip) files: output width of the projection and the projector type, both from the header. */
                           val projectionDim: Long? = null, val projectorType: String? = null,
                           /** Largest attention head count and tokenizer size: the inputs of the compute-buffer estimate ([ComputeBuffer]). */
                           val attentionHeads: Long? = null, val vocabularySize: Long? = null,
    /** Image-generation family ("sd1"/"sdxl") from GGUF tensor names; null for text models. */
    val imageFamily: String? = null,
    /** Speech-to-text model (whisper.cpp ggml `.bin`) hyperparameters, read from its header; null for GGUF models. */
    val speech: SpeechModelHeader? = null,
                           /** Micro-batch the master chose in the preset for this load (null: automatic); never stored, set by [forPreset]. */
                           @Transient val microBatchOverride: Int? = null) {
    /** A vision projector (mmproj) is read from the header's architecture, never from the file name. */
    val isProjector: Boolean get() = architecture == "clip"
    /** Single-file diffusion checkpoint (UNet + text encoder + VAE), loaded by the image engine instead of llama.cpp. */
    val isImageModel: Boolean get() = imageFamily != null
    /** Speech-to-text model (whisper.cpp), read from its ggml header; it is never a chat model. */
    val isSpeechModel: Boolean get() = speech != null
    /** Why this file cannot run as a chat model by itself, read from its header (never its file name), or null. */
    val notLoadable: String? get() = if (isProjector) "This file is a vision projector (mmproj), not a language model. " +
        "Associate it with a compatible model in the library to give that model image input."
        else if (isSpeechModel) "This file is a speech-to-text model (whisper.cpp), not a language model. Select it as the speech model instead." else null
    /** This descriptor as the load of [preset] will run it: an explicit micro-batch of the preset enters the KV and compute-buffer estimates. */
    fun forPreset(preset: ModelPreset): ModelDescriptor = copy(microBatchOverride = preset.microBatchSize.takeIf { it > 0 })
    /** KV cache bytes for [context] tokens, or null when the layout is unknown for this architecture or metadata. */
    fun kvBytes(context: Int, cache: KvCacheMode = KvCacheMode.F16): Long? = kvBytes(context, KvFormat.symmetric(cache))
    /** Same for an asymmetric K/V [format]; [microBatch] and [recurrentSnapshots] are the loaded engine's values when known. */
    fun kvBytes(context: Int, format: KvFormat, microBatch: Int = RuntimeLimits.MICRO_BATCH,
                recurrentSnapshots: Int = RuntimeLimits.RECURRENT_SNAPSHOTS): Long? = runCatching {
        require(context > 0)
        if (architecture !in KvShapeReader.SUPPORTED) return null
        val total = layers ?: return null; val heads = kvHeads ?: return null; val keyDim = keyDimensions ?: return null
        if (!keyOnlyCache && valueDimensions == null) return null
        if (hybrid == HybridLayout.UNKNOWN) return null
        val recurrent = hybrid?.recurrentLayers ?: 0L; require(recurrent in 0..total)
        val state = hybrid?.stateBytes ?: 0L; require(state >= 0 && (recurrent == 0L) == (state == 0L))
        val full = KvClass(heads, keyDim, if (keyOnlyCache) null else valueDimensions)
        val windowed = if (slidingWindow != null && slidingLayers != null && slidingLayers in 0..total - recurrent) slidingLayers else 0L
        KvAllocation.bytes(context, format, full, total - recurrent - windowed, windowKv ?: full, windowed, slidingWindow, state, microBatch, recurrentSnapshots)
    }.getOrNull()
    companion object {
        fun inspect(file: File): ModelDescriptor = fromMetadata(GgufMetadata.read(file), file.length())

        /** Descriptor of a weight file whose remote or library name is [path]: a `.bin` is read as a whisper.cpp ggml model
         *  (its magic is validated), any other as GGUF. The file may carry a temporary suffix; only [path] decides the reader. */
        fun describe(file: File, path: String = file.name): ModelDescriptor =
            if (ModelFileNames.isSpeechFile(path)) java.io.RandomAccessFile(file, "r").use { speech(SpeechModelHeader.read(FileGgufSource(it)), file.length()) } else inspect(file)

        /** Same for a remote file: [path] decides the reader, the byte source supplies the bytes; the length is the source's. */
        fun describe(source: GgufByteSource, path: String): ModelDescriptor =
            if (ModelFileNames.isSpeechFile(path)) speech(SpeechModelHeader.read(source), source.length) else inspect(source)

        /** Descriptor of a whisper.cpp model: no chat architecture, one audio input, the weight type from the header. */
        fun speech(header: SpeechModelHeader, bytes: Long): ModelDescriptor = ModelDescriptor(architecture = "whisper", name = null,
            quantization = header.quantization, declaredInputs = listOf("audio"), contextLength = null, bytes = bytes,
            metadataSource = "ggml header", speech = header)
        /** Descriptor from any byte source (a remote header read on demand); the length is the source's total length. */
        fun inspect(source: GgufByteSource): ModelDescriptor = fromMetadata(GgufMetadata.read(source), source.length)

        /** A looped graph (KV layers beyond block_count, such as nanbeige) runs blocks again: its streamed layout charges the whole mapped file. */
        private fun streamLayout(data: Map<String, Any>, shape: KvShape?): StreamLayout? {
            val blocks = (data["${data["general.architecture"]}.block_count"] as? Number)?.toLong()
            val repeats = shape != null && blocks != null && shape.layers != blocks
            (data["tensorStream"] as? StreamAccumulator)?.let { return it.finish(repeats) }
            return (data["tensorInfos"] as? List<*>)?.let { infos -> StreamLayout.from(infos.filterIsInstance<TensorSpan>(), repeats) }
        }

        /** Descriptor from parsed GGUF metadata; pure, so checks can pass synthetic metadata maps. */
        internal fun fromMetadata(data: Map<String, Any>, bytes: Long): ModelDescriptor {
            val architecture = data["general.architecture"] as? String
            fun number(suffix: String) = (data["$architecture.$suffix"] as? Number)?.toLong()?.takeIf { it > 0 }
            val inputs = buildList {
                if ((data["vocabularySize"] as? Long ?: 0) > 0 && data["tokenizer.ggml.model"] is String) add("text")
                if (data["clip.has_vision_encoder"] == true) add("images")
                if (data["clip.has_audio_encoder"] == true) add("audio")
            }
            val fileType = (data["general.file_type"] as? Number)?.toInt()
            val shape = KvShapeReader.read(data, architecture)
            val stream = data["tensorStream"] as? StreamAccumulator
            val imageFamily = if (stream?.diffusionModel == true && stream.condStage && stream.firstStage) (if (stream.clipG) "sdxl" else "sd1") else null
            return ModelDescriptor(architecture, (data["general.name"] as? String)?.take(200), QuantizationNames.label(fileType, stream?.dominantType),
                inputs, number("context_length"), bytes, tokenizer = data["tokenizer.ggml.model"] as? String,
                layers = shape?.layers ?: number("block_count"), keyDimensions = shape?.full?.keyDimensions,
                valueDimensions = shape?.full?.valueDimensions, kvHeads = shape?.full?.kvHeads,
                slidingWindow = shape?.windowSize, slidingLayers = shape?.windowLayers, hybrid = shape?.hybrid,
                windowKv = shape?.window, keyOnlyCache = shape?.keyOnly ?: false,
                streamLayout = streamLayout(data, shape), embeddingLength = number("embedding_length"),
                projectionDim = (data["clip.vision.projection_dim"] as? Number)?.toLong()?.takeIf { it > 0 },
                projectorType = (data["clip.projector_type"] as? String)?.take(64),
                attentionHeads = ((data["$architecture.attention.head_count"] as? List<*>)?.mapNotNull { (it as? Number)?.toLong() }?.maxOrNull()
                    ?: number("attention.head_count"))?.takeIf { it > 0 },
                vocabularySize = (data["vocabularySize"] as? Long)?.takeIf { it > 0 }, imageFamily = imageFamily)
        }
    }
}
