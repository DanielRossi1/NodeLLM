package nodellm.gateway

import nodellm.core.*

/** Facts the model needs at the start of each step: the rename the request asks for, until it is done. Joined into the step notes of [ConversationParameters] (rendered in the latest user turn). */
internal object ConversationStepNote {
    /** Names the source and target of the requested rename; null when the request names none or a successful move has made it. */
    fun renameLine(run: ConversationRun): String? {
        val request = run.request.messages.lastOrNull { it.role == "user" }?.content.orEmpty()
        val (source, target) = RenameRequest.requested(request, ConversationFinalGate.earlierRequests(run.request.messages)) ?: return null
        if (ConversationEvidence.performed(run.progress, Claim(WorkKind.RENAME, listOf(source, target), null))) return null
        return "Requested rename: $source → $target (source → target)."
    }
}
