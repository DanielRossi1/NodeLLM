package nodellm.gateway

import com.google.gson.JsonObject

/**
 * Storage bounds of one user's chat history. A chat is a conversation family: the original and every version made by
 * editing or regenerating count once toward [maxChats], and versions of a chat are not capped
 * and are never removed automatically (only explicit user deletion removes them). [maxRecords] is the hard bound on stored records (chats plus versions); reaching a bound refuses the new record.
 * The limit messages are returned to the user as written, so they say what to do.
 */
class HistoryLimits(val maxChats: Int = 2000, val maxRecords: Int = 6000) {
    init { require(maxChats > 0 && maxRecords >= maxChats) }

    internal fun chatsReached(chats: Int) = HistoryLimit("You have $chats chats, the limit is $maxChats. Delete or archive old chats to continue.")
    internal fun recordsReached(records: Int) = HistoryLimit("You have $records saved chats and versions, the limit is $maxRecords. Delete old chats or versions to continue.")

    /** Distinct conversations among the readable entries plus every unreadable one (an unreadable record cannot be grouped). */
    internal fun chats(listing: WorkspaceListing): Int =
        listing.readable.map { it.get("familyId")?.asString ?: it.get("id").asString }.distinct().size + listing.unreadable.size

    /** [listing] is read only when the cheap record count cannot prove there is room. */
    internal fun requireNewChat(records: Int, listing: () -> WorkspaceListing) {
        if (records >= maxRecords) throw recordsReached(records)
        if (records < maxChats) return
        val chats = chats(listing())
        if (chats >= maxChats) throw chatsReached(chats)
    }

    /** Checks the hard record bound for a new version; nothing is ever deleted to make room. */
    internal fun requireNewVersion(records: Int) { if (records >= maxRecords) throw recordsReached(records) }

    /** Import adds up to [incoming] records; each is conservatively counted as a new chat. */
    internal fun requireImport(records: Int, incoming: Int, listing: () -> WorkspaceListing) {
        if (records + incoming > maxRecords) throw recordsReached(records)
        if (records + incoming <= maxChats) return
        val chats = chats(listing())
        if (chats + incoming > maxChats) throw HistoryLimit("You have $chats chats and the backup adds $incoming; the limit is $maxChats. Delete or archive old chats, or use a smaller backup.")
    }
}
