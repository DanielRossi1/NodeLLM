package nodellm.gateway

/**
 * Texts an image run leaves in its chat row when it settles without an image. The web client writes these rows
 * (IMAGE_NOTES in web/chat-kind.js); tools/history_kind_paths_checks.mjs fails if the two lists differ.
 */
internal object ImageNotes {
    const val INTERRUPTED = "Image generation was interrupted."
    const val STOPPED = "Image generation was stopped."
    const val NO_IMAGE = "Image generation finished without an image."
    const val OUT_OF_MEMORY = "Image generation ran out of memory. Try a smaller size."
    const val FAILED = "Image generation failed."
    const val FAILED_UNEXPECTEDLY = "Image generation failed unexpectedly."
    val all: Set<String> = setOf(INTERRUPTED, STOPPED, NO_IMAGE, OUT_OF_MEMORY, FAILED, FAILED_UNEXPECTEDLY)
}
