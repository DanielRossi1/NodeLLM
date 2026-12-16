package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.Identity
import nodellm.core.Role
import java.io.File
import java.security.MessageDigest

/** A damaged chat header never blocks its removal, and another user's chat with the same id stays intact. */
fun main() {
    val root = File("build/damaged-chat-delete").apply { deleteRecursively(); mkdirs() }
    val workspace = UserWorkspace(root)
    fun row(type: String, text: String) = JsonObject().apply { addProperty("type", type); addProperty("text", text) }
    fun folder(user: String) = File(root, MessageDigest.getInstance("SHA-256").digest(user.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) })

    val header = workspace.createPaged("u", "Damaged header")
    val id = header.get("id").asString
    workspace.appendRows("u", id, header.get("version").asLong, listOf(row("user", "question"), row("assistant", "answer")))

    // Another user owns a chat with the same id: copy the complete record set into that user's own folder.
    val ownFolder = folder("u"); val otherFolder = folder("v").apply { mkdirs() }
    ownFolder.listFiles()!!.filter { it.name.startsWith("$id.") }.forEach { it.copyTo(File(otherFolder, it.name)) }
    check(workspace.chat("v", id) != null) { "the other user's copy is readable before the delete" }

    File(ownFolder, "$id.meta.json").writeText("not json")
    check(runCatching { workspace.chat("u", id) }.exceptionOrNull() is WorkspaceRecordInvalid) { "the header is damaged" }
    check(RunOwnerCleanup.NONE.removeChat(workspace, "u", id)) { "a damaged header does not block the delete" }
    check(ownFolder.listFiles()!!.none { it.name.startsWith("$id.") }) { "no file of the deleted id remains" }
    check(workspace.count("u") == 0) { "the damaged chat no longer counts toward the limit" }
    check(workspace.chat("v", id) != null && workspace.rows("v", id, 0).getAsJsonArray("messages").size() == 2) {
        "another user's chat with the same id is untouched"
    }
    // Route level: DELETE /api/chats/<id> removes a damaged chat too; the route must not read the damaged header first (503).
    val routed = workspace.createPaged("u", "Damaged through the route"); val routedId = routed.get("id").asString
    workspace.appendRows("u", routedId, routed.get("version").asLong, listOf(row("user", "question")))
    ownFolder.resolve("$routedId.meta.json").writeText("not json")
    val owner = Identity("u", "test", Role.USER, setOf("inference:submit", "jobs:read", "jobs:cancel"))
    val reply = WorkspaceRoutes(workspace).handle(owner, "DELETE", "/api/chats/$routedId", null, ByteArray(0))!!
    check(reply.status == 200) { "a damaged chat is removed through the route: ${reply.status} ${reply.body}" }
    check(ownFolder.listFiles()!!.none { it.name.startsWith("$routedId.") }) { "the routed delete removes the damaged chat's records" }
    check(WorkspaceRoutes(workspace).handle(owner, "DELETE", "/api/chats/$routedId", null, ByteArray(0))!!.status == 404) { "a second delete reports the chat as gone" }
    root.deleteRecursively()
    println("Damaged chat delete checks passed: a damaged header is removed with its records (storage and route), and the other user's chat is kept")
}
