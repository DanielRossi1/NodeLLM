package nodellm.gateway

import nodellm.core.KeyStatus

/**
 * Deletes everything stored for one client userId: chats, projects, attachments, knowledge, prompts, activity,
 * conversation runs and the skills that user created. Callers must first confirm no other key uses the userId.
 */
class UserDataEraser(private val workspace: UserWorkspace, private val attachments: AttachmentStore?,
                     private val knowledge: KnowledgeBase?, private val prompts: PromptStore, private val activity: ActivityStore,
                     private val conversations: ConversationStore?, private val skills: ModelSkills?,
                     private val copies: SkillOverrides? = null, private val chatSkills: ChatSkillStore? = null) {
    /**
     * Runs every step even when one fails, then throws one [IllegalStateException] naming the failed steps. Callers keep the key
     * and the purge mark on failure, and each step is idempotent, so a retry finishes what is left without touching what is gone.
     */
    fun erase(userId: String) {
        // Reserved identities are the phone master's; no client route may reach their data.
        require(userId.isNotBlank() && userId.lowercase() !in KeyStatus.reservedNames) { "Master data cannot be deleted from here." }
        // Skills first. A damaged registry is salvaged (valid records kept) instead of refusing, so the erase always completes.
        val steps = listOf<Pair<String, () -> Unit>>(
            "skills" to { skills?.purge(userId); Unit }, "skill copies" to { copies?.purge(userId); Unit },
            "chat skills" to { chatSkills?.purge(userId); Unit }, "conversations" to { conversations?.purge(userId); Unit },
            "projects and chats" to { workspace.purge(userId) }, "attachments" to { attachments?.purge(userId); Unit },
            "knowledge" to { knowledge?.purge(userId) }, "prompts" to { prompts.purge(userId) }, "activity" to { activity.purge(userId) })
        val failed = steps.filter { (_, step) -> runCatching(step).isFailure }.map { it.first }
        check(failed.isEmpty()) { "Some data could not be deleted (${failed.joinToString()}); the rest was deleted. Retry the deletion." }
    }
}
