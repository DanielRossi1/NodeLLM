package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import nodellm.core.Identity
import nodellm.core.Role

private fun limitRow(type: String, text: String) = JsonObject().apply { addProperty("type", type); addProperty("text", text) }

/** Regression: each chat and each version counted against 100 and the user saw "Could not save". Chats are counted; versions are uncapped and kept. */
fun main() {
    check(HistoryLimits().maxChats >= 2000)
    val limits = HistoryLimits(maxChats = 3, maxRecords = 200)
    val store = UserWorkspace(limits = limits); val user = "limit-user"
    fun chat(title: String) = store.saveChat(user, null, JsonObject().apply {
        addProperty("title", title); add("messages", JsonArray().apply { add(limitRow("user", "Hello")); add(limitRow("assistant", "Hi")) })
    }).get("id").asString.also { store.migrate(user, it) }
    val first = chat("One")
    // Versions of one chat do not consume chat slots: four records, still one chat.
    repeat(3) { store.fork(user, first, store.chat(user, first)!!.get("version").asLong, 0, "edit", "Variant $it") }
    check(store.count(user) == 4 && store.chatCount(user) == 1)
    // Regression: no per-chat version cap and no automatic pruning; every version stays, even beyond the former 50.
    val ids = store.family(user, first).map { it.get("id").asString }.toMutableList()
    repeat(60) { store.fork(user, first, store.chat(user, first)!!.get("version").asLong, 0, "edit", "Extra $it") }
    val kept = store.family(user, first).map { it.get("id").asString }
    check(kept.size == 64 && kept.containsAll(ids)) { "versions kept: ${kept.size}" }
    // Explicit deletion of one version still works.
    store.delete(user, kept.last())
    check(store.family(user, first).size == 63)
    // New chats are still allowed until the chat limit, even with a full family.
    chat("Two"); chat("Three")
    check(store.chatCount(user) == 3 && store.count(user) == 65) { "${store.count(user)}" }
    val blocked = runCatching { chat("Four") }.exceptionOrNull()
    check(blocked is HistoryLimit && blocked.message == "You have 3 chats, the limit is 3. Delete or archive old chats to continue.") { "$blocked" }
    check(runCatching { store.createPaged(user, "Five") }.exceptionOrNull() is HistoryLimit)
    // Over HTTP the user sees the actionable message, not "Could not save".
    val identity = Identity(user, "key", Role.USER, setOf("inference:submit", "jobs:read", "jobs:cancel"))
    val reply = WorkspaceRoutes(store).handle(identity, "POST", "/api/chats", "application/json",
        """{"title":"Six","messages":[]}""".toByteArray())!!
    check(reply.status == 413 && "You have 3 chats, the limit is 3." in reply.body && "Could not save" !in reply.body) { reply.body }
    // Deleting a chat frees a slot.
    store.deleteFamily(user, first)
    check(store.chatCount(user) == 2); chat("Seven")
    // The record count is the hard bound on storage.
    val tight = UserWorkspace(limits = HistoryLimits(maxChats = 2, maxRecords = 2))
    tight.createPaged("u", "a"); tight.createPaged("u", "b")
    val full = runCatching { tight.createPaged("u", "c") }.exceptionOrNull()
    check(full is HistoryLimit && "saved chats and versions" in full.message!!) { "$full" }
    // At the hard bound a new version is refused with a clear message and nothing is deleted.
    val roomy = UserWorkspace(limits = HistoryLimits(maxChats = 2, maxRecords = 3)); val v = roomy.saveChat("u", null, JsonObject().apply {
        addProperty("title", "a"); add("messages", JsonArray().apply { add(limitRow("user", "Hello")); add(limitRow("assistant", "Hi")) })
    }).get("id").asString.also { roomy.migrate("u", it) }
    roomy.fork("u", v, roomy.chat("u", v)!!.get("version").asLong, 0, "edit", "x"); roomy.fork("u", v, roomy.chat("u", v)!!.get("version").asLong, 0, "edit", "y")
    val refused = runCatching { roomy.fork("u", v, roomy.chat("u", v)!!.get("version").asLong, 0, "edit", "z") }.exceptionOrNull()
    check(refused is HistoryLimit && "Delete old chats or versions" in refused.message!! && roomy.count("u") == 3) { "$refused" }
    println("History limit checks passed: chats counted by family, versions never pruned, actionable message, hard record bound")
}
