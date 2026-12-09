package nodellm.core

/** Post-generation consistency of the prompt token count; a mismatch is logged, never a reason to fail an answer already streamed. */
object PromptTokenCheck {
    /** Null when the native count matches the count planned for the window; otherwise a one-line diagnostic. */
    fun mismatch(planned: Int, native: Int): String? =
        if (planned == native) null else "Prompt token count differs: planned $planned, native $native (answer kept)"
}
