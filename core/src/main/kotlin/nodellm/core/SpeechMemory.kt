package nodellm.core

/**
 * RAM estimate of one whisper.cpp model at run time. ESTIMATE, not a measurement: the phase-3 runtime has not yet been
 * measured on a phone. Terms follow whisper.cpp v1.9.6 (src/whisper.cpp):
 * - weights: the file size (tensors are loaded in the file's own types);
 * - decoder self-attention cache: K and V, F16, n_text_layer x pad256(n_text_ctx) x n_text_state (whisper_kv_cache_init, n_ctx padded to 256);
 * - decoder cross-attention cache: K and V, F16, n_text_layer x pad256(n_audio_ctx) x n_text_state;
 * - encoder attention scores: one F32 score matrix per head (n_audio_ctx squared), counted twice for the softmax copy;
 * - encoder activations: about eight live tensors of n_audio_state x n_audio_ctx F32;
 * - a fixed runtime margin (allocator slack, mel and PCM buffers).
 * Cross-check: with these terms the estimate lands within about 5 percent of the whisper.cpp README memory table (tiny ~273 MB,
 * base ~388 MB, small ~852 MB, medium ~2.1 GB, large ~3.9 GB, the README figures include the weights).
 */
data class SpeechMemoryEstimate(val weightsBytes: Long, val kvBytes: Long, val computeBytes: Long, val marginBytes: Long) {
    val totalBytes: Long get() = weightsBytes + kvBytes + computeBytes + marginBytes
}

object SpeechMemory {
    /** Attention scores are F32 and counted twice (the score matrix and its softmax copy). */
    private const val SCORE_BYTES = 4L
    private const val SCORE_COPIES = 2L
    private const val ACTIVATION_TENSORS = 8L
    private const val F32_BYTES = 4L
    private const val F16_BYTES = 2L
    private const val RUNTIME_MARGIN = 64L shl 20
    private const val PAD = 256L

    fun estimate(header: SpeechModelHeader, fileBytes: Long): SpeechMemoryEstimate {
        require(fileBytes > 0) { "The speech model file has no size" }
        val layers = header.textLayers.toLong(); val state = header.textState.toLong()
        val selfCache = 2 * layers * pad(header.textContext) * state * F16_BYTES
        val crossCache = 2 * layers * pad(header.audioContext) * state * F16_BYTES
        val frames = header.audioContext.toLong()
        val scores = header.audioHeads.toLong() * frames * frames * SCORE_BYTES * SCORE_COPIES
        val activations = header.audioState.toLong() * frames * F32_BYTES * ACTIVATION_TENSORS
        return SpeechMemoryEstimate(fileBytes, selfCache + crossCache, scores + activations, RUNTIME_MARGIN)
    }

    private fun pad(value: Int): Long = (value.toLong() + PAD - 1) / PAD * PAD
}
