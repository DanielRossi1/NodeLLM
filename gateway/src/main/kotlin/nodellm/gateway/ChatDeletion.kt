package nodellm.gateway

import com.google.gson.JsonObject
import java.util.UUID

/**
 * Deletes one chat. Two rules keep shared data safe:
 * - A readable chat is refused (WorkspaceUnreadable, nothing changed) while any record of its owner is unreadable: that record
 *   may reference the chat's attachments or the family title, and those references cannot be seen.
 * - A damaged header never blocks removal. The chat's own keyed records are removed; attachments and the family title stay,
 *   because records are keyed by their owning chat, so no other chat's data lives under the damaged chat's keys.
 */
internal class ChatDeletion(
    private val load: (String, String) -> JsonObject?,
    private val listingOf: (String) -> WorkspaceListing,
    private val storedNames: (String) -> List<String>,
    private val remove: (String, String) -> Unit,
    private val paged: PagedChatArchive,
    private val links: WorkspaceAttachmentLinks,
    private val titles: ChatTitles,
) {
    /** Throws WorkspaceUnreadable when [id] is readable and the owner has a damaged record; does not change anything. */
    fun requireDeletable(user: String, id: String) {
        UUID.fromString(id)
        if (readable { load(user, id) } != null) listingOf(user).complete()
    }

    fun delete(user: String, id: String): Boolean {
        UUID.fromString(id)
        val original = readable { load(user, id) }
        if (original == null) {
            storedNames(user).filter { it == id || it == "$id.meta" || it.startsWith("$id.record.") }
                .sortedBy { it != "$id.meta" }.forEach { remove(user, it) }
            return true
        }
        val remaining = listingOf(user).complete().filter { it.get("id").asString != id }
        val expired = links.pendingDeletion(user, id, remaining)
        paged.delete(user, id)
        remove(user, id)
        links.delete(user, expired)
        titles.prune(user, original, remaining)
        return true
    }

    companion object {
        /** The chat when its stored records read cleanly; null when it is absent or its header is damaged. */
        fun <T> readable(load: () -> T?): T? = try { load() } catch (_: WorkspaceRecordInvalid) { null }
    }
}
