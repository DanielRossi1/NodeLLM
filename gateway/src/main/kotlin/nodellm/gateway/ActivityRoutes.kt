package nodellm.gateway

import nodellm.core.Identity

internal object ActivityRoutes {
    fun view(identity: Identity, activity: ActivityStore, workspace: UserWorkspace, files: AttachmentStore?): Reply = try {
        val chats = workspace.list(identity.userId)
        val families = chats.map { it.get("familyId")?.asString ?: it.get("id").asString }.distinct().size
        Reply.json(200, activity.view(identity.userId) + mapOf("savedChats" to families,
            "storedAttachments" to (files?.list(identity.userId)?.size ?: 0)))
    } catch (_: Exception) { Reply.error(503,"ACTIVITY_UNAVAILABLE","Activity cannot be read. Retry later; existing data was not replaced.") }
}
