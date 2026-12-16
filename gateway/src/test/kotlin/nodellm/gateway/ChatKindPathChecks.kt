package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import nodellm.core.*
import java.io.File

/** Every plausible path by which a chat whose first exchange is an image prompt could be stored or derived as text. */
fun main() {
    val root = File("build/chat-kind/paths").apply { deleteRecursively(); mkdirs() }
    val store = UserWorkspace(root, AttachmentStore(root.resolve("files"))); val user = "kind-paths"
    val folder = File(root, sha(user))
    fun kind(id: String): String = store.chat(user, id)!!.get("kind").asString
    fun append(id: String, vararg rows: JsonObject) = store.appendRows(user, id, store.chat(user, id)!!.get("version").asLong, rows.toList())
    /** The outcome of a run replaces its pending answer in place, as the web client does with a PATCH. */
    fun settle(id: String, index: Int, type: String, text: String) = store.patchRow(user, id, store.chat(user, id)!!.get("version").asLong, index, 0, text,
        JsonObject().apply { addProperty("type", type); addProperty("complete", true); add("imageJob", JsonNull.INSTANCE); add("jobId", JsonNull.INSTANCE); addProperty("imageNote", true) })
    fun legacyRecord(title: String, vararg rows: JsonObject): String {
        val data = JsonObject().apply { addProperty("title", title); add("messages", JsonArray().apply { rows.forEach(::add) }) }
        val id = store.saveChat(user, null, data).get("id").asString
        stripKind(File(folder, "$id.json")); return id
    }

    // Modern client, image kind chosen before the first save: the kind is stored, and a failed run keeps it.
    val chosen = store.createPaged(user, "A red fox in snow", kind = ChatKind.IMAGE).get("id").asString
    append(chosen, row("user", "a red fox in snow"), pending())
    settle(chosen, 1, "error", ImageNotes.INTERRUPTED)
    check(kind(chosen) == ChatKind.IMAGE) { "An explicit image kind survives a settled failure" }
    val stopped = store.createPaged(user, "A red fox in snow", kind = ChatKind.IMAGE).get("id").asString
    append(stopped, row("user", "a red fox in snow"), pending())
    settle(stopped, 1, "error", ImageNotes.STOPPED)
    check(kind(stopped) == ChatKind.IMAGE) { "A modern stopped run keeps the explicit image kind with its stop note" }

    // Derived chat (no kind supplied): the prompt and its pending answer are saved together, as the image run does.
    // The pending answer is the image evidence, so the chat becomes image before the run settles, and a failure keeps it.
    val derived = store.createPaged(user, "A red fox in snow photograph").get("id").asString
    check(kind(derived) == ChatKind.TEXT) { "An empty derived chat is text until an image row arrives" }
    append(derived, row("user", "a red fox in snow"), pending())
    check(kind(derived) == ChatKind.IMAGE) { "A pending image answer in the first save makes the chat an image chat" }
    settle(derived, 1, "error", ImageNotes.INTERRUPTED)
    check(kind(derived) == ChatKind.IMAGE) { "A failed run keeps the derived image kind" }

    // Genuine text chat: a text prompt that mentions a photograph, answered by a text model, has no image evidence.
    val text = store.createPaged(user, "A red fox in snow photograph").get("id").asString
    append(text, row("user", "a red fox in snow photograph"), row("assistant", "I cannot generate images here."))
    check(kind(text) == ChatKind.TEXT) { "A text exchange whose prompt mentions a photograph stays text" }

    // Explicit text kind from the client: an image-looking prompt is kept as text, the client chose it.
    val explicitText = store.createPaged(user, "A red fox in snow photograph", kind = ChatKind.TEXT).get("id").asString
    append(explicitText, row("user", "a red fox in snow photograph"), pending())
    check(kind(explicitText) == ChatKind.TEXT) { "An explicit text kind is never changed by a later image row" }

    // Pre-kind non-paged record: a pending image answer is image evidence and is kept.
    val legacyPending = legacyRecord("Legacy pending", row("user", "a red fox in snow"), pending())
    check(kind(legacyPending) == ChatKind.IMAGE) { "A pre-kind record with a pending image answer reads as image" }

    // Pre-kind non-paged record whose image run settled as a stop or failure: the note is the only evidence left, so it derives image.
    // The derived marker is written back with the kind and never returned to the client.
    val legacySettled = legacyRecord("Legacy failed", row("user", "a red fox in snow"), row("error", ImageNotes.INTERRUPTED))
    check(kind(legacySettled) == ChatKind.IMAGE) { "A pre-kind record whose image run failed derives image from its stop note" }
    check(File(folder, "$legacySettled.json").readText().contains("\"kindDerived\":true")) { "The derived image kind is written back with its marker" }
    check(!store.chat(user, legacySettled)!!.has(ChatKind.DERIVED)) { "Derivation markers stay internal on every read" }
    val legacyStopped = legacyRecord("Legacy stopped", row("user", "a red fox in snow"), row("assistant", ImageNotes.STOPPED))
    check(kind(legacyStopped) == ChatKind.IMAGE) { "A pre-kind record whose run was stopped (assistant note) derives image" }
    val legacyText = legacyRecord("Legacy text error", row("user", "a red fox in snow photograph"), row("error", "Model unavailable."))
    check(kind(legacyText) == ChatKind.TEXT) { "A pre-kind text record with an ordinary error stays text" }
    val explicitTextNote = store.createPaged(user, "Explicit text note", kind = ChatKind.TEXT).get("id").asString
    append(explicitTextNote, row("user", "a red fox in snow photograph"), row("error", ImageNotes.STOPPED))
    check(kind(explicitTextNote) == ChatKind.TEXT) { "An explicit text kind is never changed by a stop note" }

    // Pre-kind paged header: the archived pending answer is image evidence.
    val legacyPaged = store.createPaged(user, "Legacy paged").get("id").asString
    append(legacyPaged, row("user", "a red fox in snow"), pending())
    File(folder, "$legacyPaged.meta.json").also { stripKind(it); dropMarkers(it) }
    check(kind(legacyPaged) == ChatKind.IMAGE) { "A pre-kind paged header with an archived pending answer derives image" }

    // Migration of a pre-kind record to a paged chat keeps the derived image kind.
    val migrating = legacyRecord("Legacy migrate", row("user", "a red fox in snow"), pending())
    check(store.migrate(user, migrating).get("kind").asString == ChatKind.IMAGE) { "Migrating a pre-kind image record keeps the image kind" }
    val migratedStop = legacyRecord("Legacy migrate stop", row("user", "a red fox in snow"), row("error", ImageNotes.FAILED))
    kind(migratedStop) // the first read writes the derived kind and its marker back, as the client sees it before migrating
    check(store.migrate(user, migratedStop).get("kind").asString == ChatKind.IMAGE) { "Migrating a derived stop-note record keeps image" }
    val migratedHeader = File(folder, "$migratedStop.meta.json").readText()
    check(migratedHeader.contains("\"kindDerived\":true") && !migratedHeader.contains("kindExplicit")) { "A derived kind migrates as derived, not explicit: $migratedHeader" }

    // A pre-kind record whose run settled as a note keeps its image kind when it is saved again, even if nothing read it first.
    val savedLegacy = legacyRecord("Legacy saved", row("user", "a red fox in snow"), row("error", ImageNotes.FAILED))
    val savedAgain = store.saveChat(user, savedLegacy, JsonObject().apply { addProperty("title", "Legacy saved"); add("messages", JsonArray().apply { add(row("user", "a red fox in snow")); add(row("error", ImageNotes.FAILED)) }) })
    check(savedAgain.get("kind").asString == ChatKind.IMAGE) { "Saving a pre-kind record keeps the image kind derived from its own note" }
    // Saves read the marker, not the wording: a text chat whose error row quotes an image note stays text.
    val quoted = store.createPaged(user, "Quoted note").get("id").asString
    append(quoted, row("user", "a red fox in snow photograph"), row("error", ImageNotes.FAILED))
    check(kind(quoted) == ChatKind.TEXT) { "An error row that quotes an image note does not make an image chat" }
    val marked = store.createPaged(user, "Marked note").get("id").asString
    append(marked, row("user", "a red fox in snow"), imageNoteRow(ImageNotes.FAILED))
    check(kind(marked) == ChatKind.IMAGE) { "A marked image note makes an image chat" }
    // The marker survives a fork: the copied rows keep the note, and the fork keeps the image kind.
    append(marked, row("user", "a red fox, again"))
    val notedFork = store.fork(user, marked, store.chat(user, marked)!!.get("version").asLong, 2, "edit", "a red fox, edited").get("id").asString
    check(store.rows(user, notedFork, 0).getAsJsonArray("messages").any { it.asJsonObject.get("imageNote")?.asBoolean == true } && kind(notedFork) == ChatKind.IMAGE) { "A fork keeps the image note and image kind" }

    // Forks copy the kind of the chat they branch from.
    val imageSource = store.createPaged(user, "Image source", kind = ChatKind.IMAGE).get("id").asString
    append(imageSource, row("user", "a red fox in snow"), generatedNote())
    val imageFork = store.fork(user, imageSource, store.chat(user, imageSource)!!.get("version").asLong, 1, "regenerate", null).get("id").asString
    check(kind(imageFork) == ChatKind.IMAGE) { "A fork of an image chat stays image" }
    val textSource = store.createPaged(user, "Text source", kind = ChatKind.TEXT).get("id").asString
    append(textSource, row("user", "a red fox in snow photograph"), row("assistant", "I cannot generate images here."))
    val textFork = store.fork(user, textSource, store.chat(user, textSource)!!.get("version").asLong, 1, "regenerate", null).get("id").asString
    check(kind(textFork) == ChatKind.TEXT) { "A fork of a text chat stays text" }
    println("ChatKindPathChecks passed")
}
