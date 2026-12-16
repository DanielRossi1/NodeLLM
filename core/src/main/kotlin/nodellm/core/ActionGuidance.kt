package nodellm.core

/** Short rule rendered in every prompt, whatever the saved prompt says: no claimed actions. The reply language is set by the turn tail only. */
object ActionGuidance {
    const val NO_CLAIMS = "Say a file was created or edited, code ran, or a search or page was read only when a tool call in this turn returned success; otherwise say it did not happen."
    const val TEXT = NO_CLAIMS
}
