package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.IOException

/** Paged chats with rows lost mid-delete, a header write that fails on read, a delete interrupted part way, and listing of a damaged entry. */
fun main() {
    val user = "recovery"
    val store = HashMap<String, JsonObject>()
    var failMeta = false
    var failRecords = false
    fun write(owner: String, name: String, value: JsonObject) { if (failMeta && name.endsWith(".meta")) throw IOException("disk full"); store[name] = value.deepCopy() }
    fun read(owner: String, name: String): JsonObject? = store[name]?.deepCopy()
    fun remove(owner: String, name: String) { if (failRecords && ".record." in name) throw IllegalStateException("interrupted"); store.remove(name) }
    val paged = PagedChatArchive(::read, ::write, ::remove, { 1_000L })
    fun row(text: String) = JsonObject().apply { addProperty("type", "user"); addProperty("text", text) }
    val id = "00000000-0000-4000-8000-0000000000a1"
    paged.create(user, "Recovery", id, listOf(row("one"), row("two")))
    val lost = store["$id.meta"]!!.getAsJsonArray("refs").last().asString
    val lostRow = store.getValue(lost)

    // A header from before the kind rule, whose second row is gone: reads keep working and the rule is not stamped yet.
    store["$id.meta"]!!.remove(ChatKind.RULE)
    store.remove(lost)
    val listed = paged.header(user, id) ?: error("a missing row must not hide the chat")
    check(paged.view(listed).get("totalMessages").asInt == 2) { "the header still lists both rows" }
    check(!store["$id.meta"]!!.has(ChatKind.RULE)) { "an incomplete derivation is not stored" }

    // The row returns: the next read derives the kind and stores the rule.
    store[lost] = lostRow
    check(paged.header(user, id)!!.has(ChatKind.RULE)) { "the next read derives and stores the rule" }

    // A failed header write on the read path: the derived copy is returned and the next read writes it.
    store["$id.meta"]!!.remove(ChatKind.RULE); failMeta = true
    check(paged.header(user, id)!!.get(ChatKind.RULE)?.asInt == ChatKind.RULE_VERSION) { "a failed write still returns the derived header" }
    check(!store["$id.meta"]!!.has(ChatKind.RULE)) { "the failed write stored nothing" }
    failMeta = false
    paged.header(user, id); check(store["$id.meta"]!!.has(ChatKind.RULE)) { "the next read retries the write" }

    // A whole-record chat whose write fails on read: the derived copy is still returned.
    val legacy = JsonObject().apply { addProperty("id", "legacy"); add("messages", JsonArray().apply { add(row("hi")) }) }
    var writes = 0
    val view = ChatKind.ensureLegacy(legacy) { writes++; throw IOException("disk full") }
    check(writes == 1 && view.get("kind").asString == ChatKind.TEXT && !view.has(ChatKind.DERIVED)) { "a failed legacy write still returns the derived chat" }

    // Delete removes the header first: an interrupted delete leaves no visible chat.
    failRecords = true
    runCatching { paged.delete(user, id) }
    failRecords = false
    check(paged.header(user, id) == null && "$id.meta" !in store) { "an interrupted delete hides the chat" }

    // A damaged entry is one unreadable entry; storage I/O still fails the listing.
    val listing = WorkspaceListing.scan(listOf("good", "broken", "gone")) { entry ->
        when (entry) {
            "good" -> JsonObject().apply { addProperty("updatedAt", 1L) }
            "broken" -> throw WorkspaceRecordInvalid("Archived message unavailable")
            else -> null
        }
    }
    check(listing.readable.size == 1 && listing.unreadable == listOf("broken", "gone")) { "a failed entry is unreadable: $listing" }
    check(runCatching { WorkspaceListing.scan(listOf("x")) { throw IOException("disk") } }.exceptionOrNull() is IOException) { "I/O still fails the listing" }

    // A missing or invalid archived row is a damaged record for every operation that reads it, never a plain error.
    val second = "00000000-0000-4000-8000-0000000000a2"
    paged.create(user, "Damaged rows", second, listOf(row("one"), row("two")))
    val refs = store.getValue("$second.meta").getAsJsonArray("refs")
    val version = store.getValue("$second.meta").get("version").asLong
    fun damagedRecord(action: () -> Unit) = runCatching(action).exceptionOrNull() is WorkspaceRecordInvalid
    store.remove(refs[1].asString)
    check(damagedRecord { paged.rows(user, second, 0) }) { "a missing row reads as a damaged record" }
    check(damagedRecord { paged.patch(user, second, version, 1, 0, "x", JsonObject()) }) { "a missing row cannot be patched as an error" }
    check(damagedRecord { paged.removeExchange(user, second, version, 1) }) { "a missing row cannot be removed as an error" }
    store[refs[0].asString] = JsonObject().apply { addProperty("type", "bogus"); addProperty("text", "x") }
    check(damagedRecord { paged.rows(user, second, 0) }) { "a row that fails validation is a damaged record" }
    println("Paged recovery checks passed: missing rows, failed header writes, interrupted delete, damaged listing entries, damaged rows")
}
