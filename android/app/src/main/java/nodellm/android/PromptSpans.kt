package nodellm.android

/**
 * Reserved private-use characters of the native renderer (native/prompt-spans.hpp). Text entering a prompt never keeps
 * them, so client, user, tool, skill or document text cannot forge a sentinel or close a span.
 */
internal object PromptSpans {
    const val OPEN = ''
    const val CLOSE = ''

    /** Removes every reserved character; ordinary text is unchanged. */
    fun strip(text: String): String = text.filterNot { it in ''..'' }

    /** Frames model- or user-authored text placed in the trusted system message as one untrusted span. */
    fun untrusted(text: String): String = strip(text).let { if (it.isEmpty()) "" else "$OPEN$it$CLOSE" }
}
