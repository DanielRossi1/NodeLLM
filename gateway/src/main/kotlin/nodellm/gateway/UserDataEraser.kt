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
    fun erase(userId: String) {
        // Reserved identities are the phone master's; no client route may reach their data.
        require(userId.isNotBlank() && userId.lowercase() !in KeyStatus.reservedNames) { "Master data cannot be deleted from here." }
        // Skills first: a damaged skill registry refuses the purge before any other data is touched, so it never stops midway.
        skills?.let { store -> store.list().filter { it.owner == userId }.forEach { store.remove(it.name, userId) } }
        copies?.purge(userId); chatSkills?.purge(userId)
        conversations?.purge(userId)
        workspace.purge(userId)
        attachments?.purge(userId)
        knowledge?.purge(userId)
        prompts.purge(userId)
        activity.purge(userId)
    }
}
