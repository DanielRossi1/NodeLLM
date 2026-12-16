package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import nodellm.core.*
import java.io.File

/** Whole-record chats: archive keeps kind markers, a false marker is no choice, and a non-string kind is a client error. */
fun main() {
    val root = File("build/chat-markers").apply { deleteRecursively(); mkdirs() }
    val store = UserWorkspace(root, AttachmentStore(root.resolve("files"))); val user = "markers"
    val folder = File(root, sha(user))
    fun raw(id: String): JsonObject = JsonInput.objectFrom(File(folder, "$id.json").readBytes(), 524_288)
    fun rewrite(id: String, edit: (JsonObject) -> Unit) { val data = raw(id); edit(data); File(folder, "$id.json").writeText(data.toString()) }
    fun chatKind(id: String): String = store.chat(user, id)!!.get("kind").asString

    // Archive and unarchive keep the chosen kind: the stored record keeps its marker, so the image rows cannot turn it into an image chat.
    val explicit = store.saveChat(user, null, JsonObject().apply {
        addProperty("title", "Chosen text chat")
        add("messages", JsonArray().apply { add(row("user", "a red fox in snow")); add(pending()) })
        addProperty("kind", ChatKind.TEXT)
    }).get("id").asString
    check(raw(explicit).get(ChatKind.EXPLICIT)?.asBoolean == true) { "the chosen kind is stored with its marker" }
    check(store.archive(user, explicit, true).get("archived").asBoolean) { "archive reports the archived chat" }
    check(raw(explicit).get(ChatKind.EXPLICIT)?.asBoolean == true) { "archive keeps the kind marker in the stored record" }
    check(chatKind(explicit) == ChatKind.TEXT) { "an explicit text chat stays text after archive" }
    store.archive(user, explicit, false)
    check(chatKind(explicit) == ChatKind.TEXT && store.kindChosen(user, explicit)) { "an explicit text chat stays text after unarchive" }

    // A kindExplicit:false marker is not a choice: the kind is derived from the rows again.
    val derived = store.saveChat(user, null, JsonObject().apply {
        addProperty("title", "Derived image chat")
        add("messages", JsonArray().apply { add(row("user", "draw a fox")); add(pending()) })
    }).get("id").asString
    rewrite(derived) { it.addProperty(ChatKind.EXPLICIT, false); it.addProperty("kind", ChatKind.TEXT); it.remove(ChatKind.RULE) }
    check(chatKind(derived) == ChatKind.IMAGE) { "kindExplicit:false is not an explicit kind; the rows derive image" }
    check(!store.kindChosen(user, derived)) { "a false marker is not a chosen kind" }
    check(runCatching { ChatKind.validate(JsonObject().apply { addProperty(ChatKind.EXPLICIT, false) }) }.isFailure) { "an import with a kind marker needs its kind" }
    ChatKind.validate(JsonObject().apply { addProperty(ChatKind.EXPLICIT, true); addProperty("kind", ChatKind.IMAGE) })

    // A non-string kind is refused as a client error before anything is written.
    fun refusedSave(kind: JsonElement): Throwable? = runCatching { store.saveChat(user, null, JsonObject().apply {
        addProperty("title", "Bad kind"); add("messages", JsonArray()); add("kind", kind) }) }.exceptionOrNull()
    check(refusedSave(JsonArray()) is IllegalArgumentException) { "an array kind is a client error" }
    check(refusedSave(JsonPrimitive(7)) is IllegalArgumentException) { "a numeric kind is a client error" }
    check(store.list(user).none { it.get("title").asString == "Bad kind" }) { "a refused save stores nothing" }
    println("Chat marker workspace checks passed: archive keeps markers, false markers are not choices, non-string kinds are client errors")
}
