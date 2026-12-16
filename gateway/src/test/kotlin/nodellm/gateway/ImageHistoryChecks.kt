package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import nodellm.core.ChatMessage
import nodellm.core.Identity
import nodellm.core.Role
import nodellm.core.Scopes
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import javax.imageio.ImageIO

private fun png(width: Int, height: Int) = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()
private fun attached(id: String, kind: String? = "image") = JsonObject().apply { addProperty("id", id); addProperty("name", "a.png"); addProperty("bytes", 10); kind?.let { addProperty("kind", it) } }

/** Images survive later turns: preview by owner, rebuilt history, persisted journal ids, schema, and the vision-off fallback. */
fun main() {
    val store = AttachmentStore(File(System.getProperty("java.io.tmpdir"), "image-history-checks").apply { deleteRecursively(); mkdirs() })
    var vision: String? = null
    val preparer = object : AttachmentPreparer by TextOnlyPreparer {
        override fun visionUnavailable() = vision
        override fun image(file: File, output: File, limits: ImageLimits): PreparedImage {
            val size = ImageHeader.size(file)!!; output.writeBytes(file.readBytes()); return PreparedImage(size.width, size.height, size.width, size.height, 1)
        }
    }
    val service = Attachments(store, preparer, executor = { it.run() })
    val source = png(40, 20)
    val meta = store.create("owner", "a.png", source.size.toLong(), null); store.append("owner", meta.id, 0, source); service.complete("owner", meta.id)
    val note = store.create("owner", "n.txt", 5, null); store.append("owner", note.id, 0, "hello".toByteArray()); service.complete("owner", note.id)
    val routes = AttachmentRoutes(service)
    fun get(user: String, id: String) = routes.handle(Identity(user, "key-$user", Role.USER, Scopes.user), "GET", "/api/attachments/$id/image", null, ByteArray(0))!!

    val preview = Gson().fromJson(get("owner", meta.id).body, JsonObject::class.java)
    check(preview["mime"].asString == "image/png" && preview["width"].asInt == 40 && Base64.getDecoder().decode(preview["base64"].asString).contentEquals(source)) { "The preview is the prepared PNG" }
    check(get("intruder", meta.id).status == 404 && get("owner", note.id).status == 404) { "Another user and documents get no preview" }

    val saved = listOf(JsonObject().apply { addProperty("type", "user"); addProperty("text", "What is this?"); add("attachments", JsonArray().apply { add(attached(meta.id)) }) },
        JsonObject().apply { addProperty("type", "assistant"); addProperty("text", "A picture."); addProperty("complete", true) },
        JsonObject().apply { addProperty("type", "user"); addProperty("text", "And the color?") })
    val rebuilt = ContinuationHistory.earlier(saved, "And the color?") { message, ids -> service.images.restore("owner", message, ids) }!!
    check(rebuilt.first().images.single().id == meta.id && rebuilt.last().images.isEmpty()) { "A later turn re-attaches the earlier image by id" }
    check(rebuilt.first().images.single().png().contentEquals(source))
    check(ContinuationHistory.earlier(saved, "And the color?") { message, ids -> service.images.restore("intruder", message, ids) }!!.first().images.isEmpty()) { "Another owner's id attaches nothing" }

    val journal = Gson().toJson(mapOf("transcript" to rebuilt))
    check(journal.contains(meta.id) && !journal.contains("load")) { "The stored journal keeps the id, never the loader: $journal" }
    check(service.images.usable(rebuilt.first()).images.size == 1)
    vision = "The active model does not accept images."
    check(service.images.usable(rebuilt.first()).images.isEmpty() && service.images.restore("owner", ChatMessage("user", "x"), listOf(meta.id)).images.isEmpty()) { "A text-only model drops history images instead of failing the chat" }

    val message = JsonObject().apply { addProperty("type", "user"); addProperty("text", "x"); add("attachments", JsonArray().apply { add(attached(meta.id)) }) }
    WorkspaceMessage.validate(message)
    for (bad in listOf("video", "")) check(runCatching { WorkspaceMessage.validate(message.deepCopy().also { it.getAsJsonArray("attachments")[0].asJsonObject.addProperty("kind", bad) }) }.isFailure) { "kind $bad" }
    check(runCatching { WorkspaceMessage.validate(message.deepCopy().also { it.getAsJsonArray("attachments")[0].asJsonObject.addProperty("extra", 1) }) }.isFailure)

    // A generated image is carried by the assistant row; error and tool rows must still refuse attachments (phone E2E, 13 Dec: the save was rejected and the exchange lost).
    val generated = JsonObject().apply { addProperty("type", "assistant"); addProperty("text", ""); addProperty("complete", true); add("attachments", JsonArray().apply { add(attached(meta.id)) }) }
    WorkspaceMessage.validate(generated)
    for (badType in listOf("error", "tool")) check(runCatching { WorkspaceMessage.validate(generated.deepCopy().also { it.addProperty("type", badType) }) }.isFailure) { "attachments on $badType" }
    // Export turns the generated attachment into a note (files stay out of backups); the inert row must still validate, on assistant too.
    val exported = HistoryFormat.inert(generated)
    check(!exported.has("attachments") && exported.getAsJsonArray("attachmentNotes").size() == 1) { "exported generated row keeps a note, not the file reference" }
    check(runCatching { WorkspaceMessage.validate(exported.deepCopy().also { it.addProperty("type", "error") }) }.isFailure) { "attachment notes on error" }
    println("Image history checks passed: preview isolation, rebuilt turns keep images, journal ids, schema, text-model fallback")
}
