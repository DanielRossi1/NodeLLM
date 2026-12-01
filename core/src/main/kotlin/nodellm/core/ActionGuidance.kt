package nodellm.core

/** Short rules rendered in every prompt, whatever the saved prompt says: language and no claimed actions. */
object ActionGuidance {
    const val LANGUAGE = "Reply in the user's language, even when these instructions are in English."
    const val NO_CLAIMS = "Say a file was created or edited, code ran, or a search or page was read only when a tool call in this turn returned success; otherwise say it did not happen."
    const val TEXT = "$LANGUAGE $NO_CLAIMS"
}
