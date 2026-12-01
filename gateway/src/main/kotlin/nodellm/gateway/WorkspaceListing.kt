package nodellm.gateway

import com.google.gson.JsonObject

internal class WorkspaceUnreadable : IllegalStateException(
    "Some saved workspace entries are unreadable. This operation needs complete information; existing data was not changed.")

/** A failed individual record remains stored and visible by ID; checked storage I/O still fails closed. */
internal data class WorkspaceListing(val readable: List<JsonObject>, val unreadable: List<String>) {
    fun complete(): List<JsonObject> {
        if (unreadable.isNotEmpty()) throw WorkspaceUnreadable()
        return readable
    }
    companion object {
        fun scan(ids: List<String>, read: (String) -> JsonObject?): WorkspaceListing {
            val good = mutableListOf<JsonObject>()
            val bad = mutableListOf<String>()
            for (id in ids) {
                try {
                    val value = read(id) ?: throw WorkspaceRecordInvalid("Saved workspace metadata is unavailable")
                    // Every value used outside the per-entry boundary is checked within it.
                    WorkspaceRecordInvalid.checked { HistoryFormat.number(value, "updatedAt", 1, 253402300799999L) }
                    good += value
                } catch (_: WorkspaceRecordInvalid) {
                    bad += id
                }
            }
            return WorkspaceListing(good.sortedByDescending { it.get("updatedAt").asLong }, bad)
        }
    }
}
