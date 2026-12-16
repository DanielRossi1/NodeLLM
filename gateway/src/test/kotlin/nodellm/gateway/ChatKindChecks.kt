package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import nodellm.core.*
import java.io.File
import java.security.MessageDigest
import java.util.UUID

internal fun row(type: String, text: String) = JsonObject().apply { addProperty("type", type); addProperty("text", text); addProperty("createdAt", 1234) }
internal fun pending() = row("assistant", "Generating image…").apply { addProperty("complete", false); addProperty("imageJob", true); addProperty("jobId", UUID.randomUUID().toString()) }
/** A generated image as saved on a finished answer: a note, because the workspace check has no attachment store. */
internal fun generatedNote() = row("assistant", "").apply { addProperty("complete", true); add("attachmentNotes", JsonArray().apply { add(JsonObject().apply { addProperty("name", "generated.png"); addProperty("bytes", 10) }) }) }
/** A settled image run as the web client saves it: the note text plus the marker that makes it image evidence. */
internal fun imageNoteRow(text: String) = row("error", text).apply { addProperty("imageNote", true) }
private fun userImage() = row("user", "What is this?").apply { add("attachments", JsonArray().apply { add(JsonObject().apply { addProperty("id", "a1"); addProperty("name", "a.png"); addProperty("bytes", 5); addProperty("kind", "image") }) }) }
internal fun sha(user: String) = MessageDigest.getInstance("SHA-256").digest(user.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }

/** Chat kind: derived from rows only for records saved before the field, kept once stored, exported and imported with the chat. */
fun main() {
    // Derivation: a user's image is vision input; a pending job or a generated image is an image exchange.
    check(ChatKind.of(sequenceOf(userImage(), row("assistant", "A cat."))) == ChatKind.TEXT) { "A user image attachment does not make an image chat" }
    check(ChatKind.of(sequenceOf(row("user", "draw"), pending())) == ChatKind.IMAGE) { "A pending image job makes an image chat" }
    check(ChatKind.of(sequenceOf(row("user", "draw"), generatedNote())) == ChatKind.IMAGE) { "A generated image note makes an image chat" }
    check(ChatKind.of(sequenceOf(row("user", "hi"), row("assistant", "hello").apply { add("attachments", JsonArray()) })) == ChatKind.TEXT) { "Empty attachment lists are text" }
    check(ChatKind.of(emptySequence()) == ChatKind.TEXT) { "An empty chat is text" }

    // Image evidence on save is structural: the marked note counts, the wording of an error row does not.
    check(ChatKind.of(sequenceOf(row("user", "draw"), imageNoteRow(ImageNotes.FAILED))) == ChatKind.IMAGE) { "A marked image note is image evidence" }
    check(ChatKind.of(sequenceOf(row("user", "a photograph"), row("error", ImageNotes.FAILED))) == ChatKind.TEXT) { "An error row that quotes an image note is not image evidence" }
    check(ChatKind.ensureLegacy(JsonObject().apply { addProperty("kind", "text"); addProperty(ChatKind.DERIVED, true); addProperty(ChatKind.RULE, 2)
        add("messages", JsonArray().apply { add(row("user", "draw")); add(row("error", ImageNotes.FAILED)) }) }) { }.get("kind").asString == ChatKind.IMAGE) {
        "A record stamped by rule 2 derives again once, with the note wording as legacy evidence" }
    check(runCatching { WorkspaceMessage.validate(imageNoteRow(ImageNotes.FAILED)) }.isSuccess) { "A marked error row is a valid record" }
    check(runCatching { WorkspaceMessage.validate(row("assistant", "draw").apply { addProperty("imageNote", true) }) }.isFailure) { "The image note marker is only for error rows" }
    check(runCatching { WorkspaceMessage.validate(imageNoteRow(ImageNotes.FAILED).apply { addProperty("imageNote", "yes") }) }.isFailure) { "The image note marker is a boolean" }

    // Validation: the field is optional; only the two kinds are accepted.
    ChatKind.validate(JsonObject())
    ChatKind.validate(JsonObject().apply { addProperty("kind", "image") })
    check(runCatching { ChatKind.validate(JsonObject().apply { addProperty("kind", "video") }) }.isFailure) { "Unknown kinds are rejected" }
    check(runCatching { ChatKind.validate(JsonObject().apply { add("kind", JsonArray()) }) }.isFailure) { "A non-text kind is rejected" }
    check(runCatching { ChatKind.requested("audio") }.isFailure) { "requested() rejects unknown kinds" }
    check(ChatKind.requested(null) == ChatKind.TEXT) { "A new chat without a kind is text" }

    // Stored kind wins: an explicit stored kind is kept, whatever an update asks for.
    fun savedKind(previous: JsonObject?, requested: String?, rows: Sequence<JsonObject>): String = JsonObject().also { ChatKind.stampSaved(it, previous, requested, rows) }.get("kind").asString
    val explicitText = JsonObject().apply { ChatKind.stamp(this, "text", explicit = true) }
    check(savedKind(explicitText, "image", emptySequence()) == ChatKind.TEXT) { "An update cannot change an explicit stored kind" }
    check(savedKind(null, "image", emptySequence()) == ChatKind.IMAGE)
    check(savedKind(null, null, sequenceOf(pending())) == ChatKind.IMAGE) { "Without a supplied kind the rows decide" }

    // Legacy records gain their derived kind once; a record stamped by the current rule is not written again.
    var writes = 0
    val legacy = JsonObject().apply { add("messages", JsonArray().apply { add(pending()) }) }
    check(ChatKind.ensureLegacy(legacy) { writes++ }.get("kind").asString == ChatKind.IMAGE && writes == 1) { "A legacy image chat derives image once" }
    check(ChatKind.ensureLegacy(JsonObject().apply { ChatKind.stamp(this, "text", explicit = false); add("messages", JsonArray()) }) { writes++ }.get("kind").asString == ChatKind.TEXT && writes == 1)
    check(ChatKind.ensureLegacy(JsonObject().apply { addProperty("kind", "text"); add("messages", JsonArray()) }) { writes++ }.get("kind").asString == ChatKind.TEXT && writes == 2) { "A text record without a stamp is derived once" }

    // Profile: the drawer filter is a saved personal preference; unknown values are refused.
    check(PersonalProfile.update(JsonObject(), JsonObject().apply { addProperty("historyKind", "image") }).get("historyKind").asString == "image")
    check(runCatching { PersonalProfile.update(JsonObject(), JsonObject().apply { addProperty("historyKind", "video") }) }.isFailure)

    // Workspace: new chats carry the kind; legacy files on disk derive it on first read and keep it.
    val root = File("build/chat-kind/tests").apply { deleteRecursively(); mkdirs() }
    val files = AttachmentStore(root.resolve("files")); val store = UserWorkspace(root, files); val user = "kind-owner"; val other = "kind-other"
    check(store.createPaged(user, "Plain").get("kind").asString == ChatKind.TEXT)
    val picture = store.createPaged(user, "Pictures", kind = "image")
    check(picture.get("kind").asString == ChatKind.IMAGE && store.chat(user, picture.get("id").asString)!!.get("kind").asString == ChatKind.IMAGE)
    check(runCatching { store.createPaged(user, "Bad", kind = "video") }.isFailure) { "A paged chat with an unknown kind is refused" }
    val appended = store.appendRows(user, picture.get("id").asString, picture.get("version").asLong, listOf(row("user", "a cat"), pending()))
    check(store.chat(user, appended.get("id").asString)!!.get("kind").asString == ChatKind.IMAGE) { "Appending rows keeps the stored kind" }

    val legacyId = store.saveChat(user, null, JsonObject().apply { addProperty("title", "Old picture"); add("messages", JsonArray().apply { add(row("user", "draw")); add(generatedNote()) }) }).get("id").asString
    val recordFile = File(File(root, sha(user)), "$legacyId.json")
    stripKind(recordFile)
    check(!recordFile.readText().contains("\"kind\"")) { "Fixture: the legacy record has no kind" }
    check(store.chat(user, legacyId)!!.get("kind").asString == ChatKind.IMAGE) { "A legacy record with a generated image reads as an image chat" }
    check(recordFile.readText().contains("\"kind\":\"image\"")) { "The derived kind is written back once" }
    val updated = store.saveChat(user, legacyId, JsonObject().apply { addProperty("title", "Old picture"); add("messages", JsonArray().apply { add(row("user", "draw")); add(generatedNote()) }); addProperty("kind", "text") })
    check(updated.get("kind").asString == ChatKind.IMAGE) { "An update cannot change a stored kind" }

    val pagedId = store.createPaged(user, "Old paged").get("id").asString
    store.appendRows(user, pagedId, store.chat(user, pagedId)!!.get("version").asLong, listOf(row("user", "draw"), generatedNote()))
    val headerFile = File(File(root, sha(user)), "$pagedId.meta.json")
    stripKind(headerFile)
    check(store.chat(user, pagedId)!!.get("kind").asString == ChatKind.IMAGE) { "A legacy paged chat derives image from its archived rows" }
    check(headerFile.readText().contains("\"kind\":\"image\"")) { "The paged header keeps the derived kind" }
    check(store.list(user).all { it.has("kind") }) { "The chat list carries the kind of every chat" }

    // Export and import: the kind travels with the chat; a backup without it derives the kind on import.
    val routes = WorkspaceRoutes(store)
    val identity = Identity(other, "fixture", Role.USER, Scopes.user)
    val exported = backupChat(routes, user, legacyId).getAsJsonArray("chats")[0].asJsonObject
    check(exported.get("kind").asString == ChatKind.IMAGE) { "The export carries the kind" }
    importBackup(routes, identity, backupChat(routes, user, legacyId))
    check(store.list(other).single { it.get("title").asString == "Old picture" }.get("kind").asString == ChatKind.IMAGE) { "An imported chat keeps its kind" }
    val withoutKind = backupChat(routes, user, pagedId).also { data -> data.getAsJsonArray("chats")[0].asJsonObject.remove("kind") }
    importBackup(routes, identity, withoutKind)
    check(store.list(other).single { it.get("title").asString == "Old paged" }.get("kind").asString == ChatKind.IMAGE) { "A backup without a kind derives it on import" }
    // The image note marker travels with its row through export and import, and the imported chat keeps its image kind.
    val noted = store.createPaged(user, "Noted failure")
    store.appendRows(user, noted.get("id").asString, noted.get("version").asLong, listOf(row("user", "a red fox in snow"), imageNoteRow(ImageNotes.FAILED)))
    importBackup(routes, identity, backupChat(routes, user, noted.get("id").asString))
    val importedNoted = store.list(other).single { it.get("title").asString == "Noted failure" }.get("id").asString
    check(store.chat(other, importedNoted)!!.get("kind").asString == ChatKind.IMAGE) { "An imported note chat keeps its image kind" }
    check(store.rows(other, importedNoted, 0).getAsJsonArray("messages").any { it.asJsonObject.get("imageNote")?.asBoolean == true }) { "The image note marker survives import" }
    // Real writer shape (image-run): a finished image is an assistant row with a generated image attachment, appended to a chat created without a kind.
    val generated = files.create(user, "generated.png", 10, null)
    val finished = row("assistant", "").apply { addProperty("complete", true); add("attachments", JsonArray().apply { add(JsonObject().apply { addProperty("id", generated.id); addProperty("name", "generated.png"); addProperty("bytes", 10); addProperty("kind", "image") }) }) }
    val drawn = store.createPaged(user, "A red fox in snow photograph")
    val drawnId = drawn.get("id").asString
    val prompted = store.appendRows(user, drawnId, drawn.get("version").asLong, listOf(row("user", "a red fox in snow")))
    check(store.chat(user, drawnId)!!.get("kind").asString == ChatKind.TEXT) { "A prompt alone keeps a derived chat text" }
    store.appendRows(user, drawnId, prompted.get("version").asLong, listOf(finished))
    check(store.chat(user, drawnId)!!.get("kind").asString == ChatKind.IMAGE) { "A finished image row makes a chat created without a kind an image chat" }
    check(!store.chat(user, drawnId)!!.has("kindDerived")) { "Derivation markers stay internal" }

    // An explicit kind is the client's choice and is kept, even when a later row carries an image.
    val chosen = store.createPaged(user, "Chosen text", kind = "text")
    store.appendRows(user, chosen.get("id").asString, chosen.get("version").asLong, listOf(finished))
    check(store.chat(user, chosen.get("id").asString)!!.get("kind").asString == ChatKind.TEXT) { "An explicit text kind is kept" }

    // Records written with the old default (kind text, no marker) re-derive once when an image row arrives; an explicit kind is never downgraded.
    val defaulted = store.createPaged(user, "Written with the old default").get("id").asString
    val defaultedFile = File(File(root, sha(user)), "$defaulted.meta.json")
    dropMarkers(defaultedFile)
    check(!defaultedFile.readText().contains("kindDerived")) { "Fixture: the old default has no marker" }
    store.appendRows(user, defaulted, store.chat(user, defaulted)!!.get("version").asLong, listOf(finished))
    check(store.chat(user, defaulted)!!.get("kind").asString == ChatKind.IMAGE) { "An old default text record re-derives image from its image row" }
    println("ChatKindChecks passed")
}

internal fun dropMarkers(file: File) {
    val data = JsonInput.objectFrom(file.readBytes(), 524_288)
    data.remove("kindDerived"); data.remove("kindExplicit")
    file.writeText(data.toString())
}

internal fun stripKind(file: File) {
    val data = JsonInput.objectFrom(file.readBytes(), 524_288)
    data.remove("kind")
    file.writeText(data.toString())
}
