package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File
import java.security.MessageDigest

/**
 * Rule for deleting a chat when a record of its owner is damaged:
 * - a readable chat is refused while a sibling record is damaged, because that record may reference the chat's attachments or family title;
 * - a damaged chat is removed with its own keyed records only; attachments and the family title stay;
 * - a damaged record of another user never affects this owner's deletion.
 */
fun main() {
    standaloneDamagedChatIsDeletable()
    readableChatWithDamagedSiblingRefuses()
    damagedChatWithSiblingsRemovesOnlyItsOwnRecords()
    otherUsersDamagedChatIsNotAffected()
    println("Damaged chat rule checks passed: a damaged standalone chat is deletable, a readable chat with a damaged sibling refuses, " +
        "a damaged chat with siblings keeps shared data, and another user's damaged chat is ignored")
}

private fun shaOf(user: String) = MessageDigest.getInstance("SHA-256").digest(user.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }

private fun standaloneDamagedChatIsDeletable() {
    val root = File(WorkspaceStorageFixture.root, "rule-standalone").apply { check(!exists()); check(mkdirs()) }
    val files = AttachmentStore(root.resolve("attachments"))
    val store = UserWorkspace(root.resolve("chats"), files)
    val attachment = files.create("owner", "solo.txt", 3, null).also { files.append("owner", it.id, 0, "abc".toByteArray()) }
    val header = store.createPaged("owner", "Solo")
    val id = header.get("id").asString
    store.appendRows("owner", id, header.get("version").asLong, listOf(JsonObject().apply {
        addProperty("type", "user"); addProperty("text", "question")
        add("attachments", JsonArray().apply { add(JsonObject().apply { addProperty("id", attachment.id); addProperty("name", "solo.txt"); addProperty("bytes", 3) }) })
    }))
    val folder = root.resolve("chats/${shaOf("owner")}")
    folder.resolve("$id.meta.json").writeText("[")
    check(RunOwnerCleanup.NONE.removeChat(store, "owner", id)) { "a damaged standalone chat is deletable" }
    check(folder.listFiles()!!.none { it.name.startsWith("$id.") }) { "its own records are removed" }
    check(files.get("owner", attachment.id) != null) { "the attachment is kept" }
    check(store.count("owner") == 0)
}

private fun readableChatWithDamagedSiblingRefuses() {
    for (withAttachment in listOf(true, false)) {
        val f = WorkspaceReferenceFixture("rule-refuse-${withAttachment}", damage = true, withAttachment = withAttachment)
        val before = f.hashes()
        val refusal = runCatching { RunOwnerCleanup.NONE.removeChat(f.store, f.user, f.original) }.exceptionOrNull()
        check(refusal is WorkspaceUnreadable) { "a readable chat with a damaged sibling refuses (attachment=$withAttachment)" }
        check(before == f.hashes()) { "a refused delete changes no file" }
    }
}

private fun damagedChatWithSiblingsRemovesOnlyItsOwnRecords() {
    val f = WorkspaceReferenceFixture("rule-damaged-target", damage = false)
    f.folder.resolve("${f.original}.meta.json").writeText("[")
    check(RunOwnerCleanup.NONE.removeChat(f.store, f.user, f.original)) { "a damaged chat with siblings is deletable" }
    check(f.folder.listFiles()!!.none { it.name == "${f.original}.meta.json" || it.name.startsWith("${f.original}.record.") }) { "its own records are removed" }
    check(f.folder.resolve("${f.original}.title.json").isFile) { "the family title is kept for the sibling" }
    check(f.store.chat(f.user, f.branch)!!.get("title").asString == "Shared family title") { "the sibling keeps the shared title" }
    check(f.files.get(f.user, f.attachment.id) != null) { "the shared attachment is kept" }
}

private fun otherUsersDamagedChatIsNotAffected() {
    val f = WorkspaceReferenceFixture("rule-other-user", damage = false)
    val other = f.store.createPaged("other", "Other user's damaged chat").get("id").asString
    val otherFolder = f.root.resolve("chats/${shaOf("other")}")
    otherFolder.resolve("$other.meta.json").writeText("[")
    val otherBefore = otherFolder.listFiles()!!.associate { it.name to it.readBytes().toList() }
    check(RunOwnerCleanup.NONE.removeChat(f.store, f.user, f.original)) { "another user's damaged chat does not block the delete" }
    check(f.store.chat(f.user, f.branch) != null) { "the owner's sibling remains" }
    check(otherFolder.listFiles()!!.associate { it.name to it.readBytes().toList() } == otherBefore) { "another user's files are byte-identical" }
}
