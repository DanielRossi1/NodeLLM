package nodellm.gateway

import com.google.gson.JsonObject

/**
 * Removes the retained runs of a chat or a project. It holds the engine lock while the runs are removed and the owner is
 * deleted, so no run can start for that owner in between. The engine lock is always taken before the workspace monitor.
 */
internal class ConversationRunCleanup(private val engine: ConversationEngine) : RunOwnerCleanup {
    override fun deleteOwner(userId: String, owner: RunOwner, ownerId: String, referencedRuns: Set<String>, precheck: () -> Unit, delete: () -> Boolean): Boolean =
        synchronized(engine.lock) {
            precheck()
            val ids = retainedRunIds(userId, owner, ownerId, referencedRuns)
            engine.store.purgeRuns(userId, ids)
            engine.runs.values.removeIf { it.identity.userId == userId && it.id in ids }
            delete()
        }

    override fun requireIdle(userId: String, owner: RunOwner, ownerId: String, referencedRuns: Set<String>) {
        synchronized(engine.lock) { retainedRunIds(userId, owner, ownerId, referencedRuns) }
    }

    /** The owner's retained and live run ids; throws [ChatRunsActive] while one of them still runs. The caller holds the engine lock. */
    private fun retainedRunIds(userId: String, owner: RunOwner, ownerId: String, referencedRuns: Set<String>): Set<String> {
        val stored = engine.store.list(userId).filter { bound(it, owner, ownerId) || it.get("id").asString in referencedRuns }
            .mapTo(mutableSetOf()) { it.get("id").asString }
        val live = engine.runs.values.filter { it.identity.userId == userId && (boundLive(it, owner) == ownerId || it.id in stored) }
        if (live.any(engine::outstanding)) throw ChatRunsActive("A reply in this ${owner.noun} is still running. Stop it, then delete the ${owner.noun}.")
        return stored + live.map { it.id }
    }
    private fun bound(record: JsonObject, owner: RunOwner, id: String) = record.get(owner.key)?.takeIf { it.isJsonPrimitive }?.asString == id
    private fun boundLive(run: ConversationRun, owner: RunOwner): String? = if (owner == RunOwner.CHAT) run.chat else run.project
}
