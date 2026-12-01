package nodellm.gateway

import com.google.gson.JsonObject

/**
 * Removes the retained runs of a chat or a project. It holds the engine lock while the runs are removed and the owner is
 * deleted, so no run can start for that owner in between. The engine lock is always taken before the workspace monitor.
 */
internal class ConversationRunCleanup(private val engine: ConversationEngine) : RunOwnerCleanup {
    override fun deleteOwner(userId: String, owner: RunOwner, ownerId: String, referencedRuns: Set<String>, delete: () -> Boolean): Boolean =
        synchronized(engine.lock) {
            val stored = engine.store.list(userId).filter { bound(it, owner, ownerId) || it.get("id").asString in referencedRuns }
                .mapTo(mutableSetOf()) { it.get("id").asString }
            val live = engine.runs.values.filter { it.identity.userId == userId && (boundLive(it, owner) == ownerId || it.id in stored) }
            if (live.any(engine::outstanding)) throw ChatRunsActive("A reply in this ${owner.noun} is still running. Stop it, then delete the ${owner.noun}.")
            val ids = stored + live.map { it.id }
            engine.store.purgeRuns(userId, ids)
            engine.runs.values.removeIf { it.identity.userId == userId && it.id in ids }
            delete()
        }
    private fun bound(record: JsonObject, owner: RunOwner, id: String) = record.get(owner.key)?.takeIf { it.isJsonPrimitive }?.asString == id
    private fun boundLive(run: ConversationRun, owner: RunOwner): String? = if (owner == RunOwner.CHAT) run.chat else run.project
}
