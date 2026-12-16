package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import nodellm.core.*
import java.io.File

/**
 * Stored derived kinds stamped by an older rule are derived again once, on read and on list. Explicit kinds never change,
 * image kinds never return to text, and a stamped chat is listed from its header alone.
 */
fun main() {
    val root = File("build/chat-kind/rule").apply { deleteRecursively(); mkdirs() }
    val store = UserWorkspace(root, AttachmentStore(root.resolve("files"))); val user = "kind-rule"
    val folder = File(root, sha(user))
    fun kind(id: String): String = store.chat(user, id)!!.get("kind").asString
    fun listed(id: String): JsonObject = store.list(user).single { it.get("id").asString == id }
    fun append(id: String, vararg rows: JsonObject) = store.appendRows(user, id, store.chat(user, id)!!.get("version").asLong, rows.toList())
    fun editJson(file: File, edit: (JsonObject) -> Unit) { val data = JsonInput.objectFrom(file.readBytes(), 524_288); edit(data); file.writeText(data.toString()) }
    fun stamped(file: File): Boolean = file.readText().contains("\"kindRule\":${ChatKind.RULE_VERSION}")
    /** The state an older build left behind: a derived text kind with its marker and no rule stamp. */
    fun oldBuild(data: JsonObject) { data.remove("kind"); data.remove(ChatKind.RULE); data.addProperty("kind", ChatKind.TEXT); data.addProperty(ChatKind.DERIVED, true) }

    // Paged chat written by the old build: its settled stop note was not image evidence, so the header says text.
    val stopped = store.createPaged(user, "A red fox in snow photograph").get("id").asString
    append(stopped, row("user", "a red fox in snow"), row("error", ImageNotes.STOPPED))
    editJson(File(folder, "$stopped.meta.json"), ::oldBuild)
    check(kind(stopped) == ChatKind.IMAGE) { "An old-build text header with a stop note reads as image" }
    check(listed(stopped).get("kind").asString == ChatKind.IMAGE) { "The list shows the re-derived image kind" }
    check(stamped(File(folder, "$stopped.meta.json"))) { "The re-derived kind is stamped with the current rule" }

    // Stamped chat: listing reads the header only, so the rows are not scanned again.
    val plain = store.createPaged(user, "Plain text").get("id").asString
    append(plain, row("user", "hello"), row("assistant", "hi"))
    folder.listFiles()!!.filter { it.name.startsWith("$plain.record.") }.forEach { check(it.delete()) }
    check(listed(plain).get("kind").asString == ChatKind.TEXT) { "A stamped chat is listed without reading its rows" }

    // Explicit text kind: the client chose it, so a stop note does not change it, even from an old build.
    val explicit = store.createPaged(user, "Explicit text", kind = ChatKind.TEXT).get("id").asString
    append(explicit, row("user", "a red fox in snow"), row("error", ImageNotes.STOPPED))
    editJson(File(folder, "$explicit.meta.json")) { it.remove(ChatKind.RULE) }
    check(kind(explicit) == ChatKind.TEXT) { "An explicit text header stays text despite a stop note" }
    check(listed(explicit).get("kind").asString == ChatKind.TEXT) { "The list keeps the explicit text kind" }

    // Derived image kind: a derived image is never downgraded when it is derived again.
    val image = store.createPaged(user, "Image chat").get("id").asString
    append(image, row("user", "a red fox in snow"), row("assistant", ImageNotes.FAILED).apply { addProperty("type", "error") })
    editJson(File(folder, "$image.meta.json")) { it.remove(ChatKind.RULE) }
    check(kind(image) == ChatKind.IMAGE) { "A derived image kind stays image when derived again" }

    // Whole-record chat written by the old build: kind text with its marker and no stamp, and a stop note in the rows.
    val whole = store.saveChat(user, null, JsonObject().apply { addProperty("title", "Old whole"); add("messages", JsonArray().apply { add(row("user", "a red fox in snow")); add(row("error", ImageNotes.STOPPED)) }) }).get("id").asString
    editJson(File(folder, "$whole.json"), ::oldBuild)
    check(kind(whole) == ChatKind.IMAGE) { "An old-build whole record with a stop note reads as image" }
    check(listed(whole).get("kind").asString == ChatKind.IMAGE) { "The list shows the whole record as image" }
    check(stamped(File(folder, "$whole.json"))) { "The whole record keeps the rule stamp" }

    // Whole-record explicit text: saved with a chosen kind, so it stays text.
    val wholeText = store.saveChat(user, null, JsonObject().apply { addProperty("title", "Chosen text"); addProperty("kind", "text"); add("messages", JsonArray().apply { add(row("user", "a red fox in snow")); add(row("error", ImageNotes.STOPPED)) }) }).get("id").asString
    check(kind(wholeText) == ChatKind.TEXT && listed(wholeText).get("kind").asString == ChatKind.TEXT) { "A chosen text kind on a whole record stays text" }

    // Later saves grow a derived kind from the saved rows; the stored kind is never downgraded.
    val saved = store.saveChat(user, whole, JsonObject().apply { addProperty("title", "Old whole"); add("messages", JsonArray().apply { add(row("user", "a red fox in snow")) }) })
    check(saved.get("kind").asString == ChatKind.IMAGE) { "A later save keeps the derived image kind" }

    // Export: a chosen kind travels with its marker; a derived kind does not, so an import derives it again.
    val routes = WorkspaceRoutes(store)
    val owner = Identity(user, "fixture", Role.USER, Scopes.user)
    fun exported(id: String): JsonObject {
        val started = routes.handle(owner, "POST", "/api/history/export", "application/json", """{"chatId":"$id","versionOnly":true}""".toByteArray())!!
        check(started.status < 300) { "Export started: ${started.status} ${started.body}" }
        val transfer = JsonInput.objectFrom(started.body.toByteArray(), HistoryFormat.MAX_BYTES).get("id").asString
        val chunk = JsonInput.objectFrom(routes.handle(owner, "GET", "/api/history/transfers/$transfer/chunks/0", "application/json", ByteArray(0))!!.body.toByteArray(), HistoryFormat.MAX_BYTES)
        routes.handle(owner, "DELETE", "/api/history/transfers/$transfer", "application/json", ByteArray(0))
        check(chunk.get("done").asBoolean) { "Fixture: the export fits one chunk" }
        return HistoryJson.parse(chunk.get("text").asString).getAsJsonArray("chats")[0].asJsonObject
    }
    check(exported(explicit).get(ChatKind.EXPLICIT)?.asBoolean == true) { "An explicit kind is exported with its marker" }
    check(!exported(image).has(ChatKind.EXPLICIT)) { "A derived kind is exported without the chosen marker" }
    check(store.list(user).none { it.has(ChatKind.DERIVED) || it.has(ChatKind.EXPLICIT) || it.has(ChatKind.RULE) }) { "Markers stay internal in the list" }
    println("ChatKindRuleChecks passed")
}
