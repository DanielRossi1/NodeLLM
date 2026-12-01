package nodellm.gateway

import com.google.gson.JsonObject

/**
 * Removes retained runs whose owners are provably gone: every chat and project the run is bound to no longer exists.
 * A run with no binding belongs to its user alone and stays. Runs that are still active, or that wait for a person, are never
 * removed. Repeating the sweep is harmless: a second pass finds nothing left to remove.
 */
internal class OrphanRunSweep(private val engine: ConversationEngine, private val exists: (String, RunOwner, String) -> Boolean) {
    /** Returns what the pass did: runs removed, and retained runs kept (live owner, no owner, or still active). */
    fun sweep(): OrphanSweepResult {
        val retained = engine.store.retainedRecords()
        val orphans = retained.filter(::isOrphan).groupBy { it.get("userId").asString }
        var removed = 0
        for ((user, records) in orphans) synchronized(engine.lock) {
            val ids = records.map { it.get("id").asString }.filter { id -> engine.runs.values.none { it.id == id && engine.outstanding(it) } }
            if (ids.isEmpty()) return@synchronized
            engine.store.purgeRuns(user, ids.toSet())
            engine.runs.values.removeIf { it.identity.userId == user && it.id in ids }
            removed += ids.size
        }
        return OrphanSweepResult(removed, retained.size - removed)
    }

    private fun isOrphan(record: JsonObject): Boolean {
        val state = record.get("state")?.takeIf { it.isJsonPrimitive }?.asString
        val user = record.get("userId")?.takeIf { it.isJsonPrimitive }?.asString
        val id = record.get("id")?.takeIf { it.isJsonPrimitive }?.asString
        if (state !in ConversationRun.terminalStates || user == null || id == null) return false
        val owners = RunOwner.values().mapNotNull { owner -> record.get(owner.key)?.takeIf { it.isJsonPrimitive }?.asString?.let { owner to it } }
        return owners.isNotEmpty() && owners.none { (owner, ownerId) -> exists(user, owner, ownerId) }
    }
}

/** Runs removed by one startup pass and retained runs kept; the phone logs both so the sweep can be verified. */
data class OrphanSweepResult(val removed: Int, val kept: Int)

/** Startup housekeeping for the node: removes orphan run records; call once off the UI thread. */
fun removeOrphanRuns(engine: ConversationEngine, workspace: UserWorkspace): OrphanSweepResult =
    OrphanRunSweep(engine) { user, owner, id -> workspace.runOwnerExists(user, owner, id) }.sweep()
