package nodellm.core

/**
 * Header-level compatibility of a vision projector with a language model. It reads only GGUF metadata: a matching file
 * name proves nothing, and a matching width proves only that the projector's output can feed this model's embeddings.
 * The real check is the attach at load (native mtmd), which can still refuse a pair this function accepts.
 */
object ProjectorCompatibility {
    /** Null when [projector] may be associated with [model]; otherwise the reason shown to the master. */
    fun reason(model: ModelDescriptor, projector: ModelDescriptor): String? {
        val width = projector.projectionDim; val embedding = model.embeddingLength
        return when {
            !projector.isProjector -> "This file is not a vision projector: its header declares the architecture " +
                "\"${projector.architecture ?: "unknown"}\", not \"clip\"."
            model.isProjector -> "A projector cannot be the language model of another projector."
            "images" !in projector.declaredInputs -> "The projector header declares no vision encoder (clip.has_vision_encoder)."
            width == null -> "The projector header does not give its projection width (clip.vision.projection_dim)."
            embedding == null -> "The model header does not give its embedding width, so the projector cannot be matched."
            width != embedding -> "The projector outputs $width values per image token but this model's embeddings are $embedding wide."
            else -> null
        }
    }
}
