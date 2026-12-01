package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import nodellm.core.*
import java.io.File
import java.security.MessageDigest

internal class WorkspaceReferenceFixture(name: String, damage: Boolean = true, withAttachment: Boolean = true) {
    val root = File(WorkspaceStorageFixture.root, name).apply { check(!exists()); check(mkdirs()) }
    val user = "owner"
    val files = AttachmentStore(root.resolve("attachments"))
    val store = UserWorkspace(root.resolve("chats"), files)
    val routes = WorkspaceRoutes(store)
    val identity = Identity(user, "fixture", Role.USER, Scopes.user)
    val owner = MessageDigest.getInstance("SHA-256").digest(user.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    val folder = root.resolve("chats/$owner")
    val attachment = files.create(user, "shared.txt", 3, null).also { files.append(user, it.id, 0, "abc".toByteArray()) }
    val original: String
    val branch: String
    init {
        var chat = store.createPaged(user, "Initial")
        original = chat.get("id").asString
        val row = JsonObject().apply {
            addProperty("type", "user"); addProperty("text", "HIDDEN NEEDLE")
            if (withAttachment) add("attachments", JsonArray().apply { add(JsonObject().apply {
                addProperty("id", attachment.id); addProperty("name", attachment.name); addProperty("bytes", 3)
            }) })
        }
        chat = store.appendRows(user, original, chat.get("version").asLong, listOf(row))
        branch = store.fork(user, original, chat.get("version").asLong, 0, "edit", "BRANCH NEEDLE").get("id").asString
        store.renameFamily(user, original, 0, "Shared family title")
        if (name == "partial-readers") {
            val extra = store.createPaged(user, "Separate conversation").get("id").asString
            folder.resolve("$extra.meta.json").writeText("[")
        }
        if (damage) folder.resolve("$branch.meta.json").writeText("[")
    }
    fun request(method: String, path: String, body: String = "{}") =
        routes.handle(identity, method, path, "application/json", body.toByteArray())!!
    fun hashes() = root.walkTopDown().filter { it.isFile }.associate {
        it.relativeTo(root).path to MessageDigest.getInstance("SHA-256").digest(it.readBytes()).joinToString("") { b -> "%02x".format(b.toInt() and 255) }
    }
}

fun main() {
    val results = JsonArray()
    for (action in listOf("delete", "delete-family", "remove-exchange")) {
        val f = WorkspaceReferenceFixture(action); val before = f.hashes()
        val outcome = runCatching {
            when (action) {
                "delete" -> f.store.delete(f.user, f.original)
                "delete-family" -> { f.store.deleteFamily(f.user, f.original); true }
                else -> { f.store.removeExchange(f.user, f.original, 2, 0); true }
            }
        }
        check(outcome.exceptionOrNull() is WorkspaceUnreadable)
        check(before == f.hashes())
        check(f.files.get(f.user,f.attachment.id)!=null && f.folder.resolve("${f.original}.title.json").isFile)
        results.add(JsonObject().apply {
            addProperty("case", action); addProperty("actionSucceeded", outcome.isSuccess)
            addProperty("exception", outcome.exceptionOrNull()?.javaClass?.name)
            addProperty("sharedAttachmentRetained", f.files.get(f.user, f.attachment.id) != null && f.files.original(f.user, f.attachment.id).isFile)
            addProperty("sharedFamilyTitleRetained", f.folder.resolve("${f.original}.title.json").isFile)
            addProperty("damagedBranchBytesRetained", f.folder.resolve("${f.branch}.meta.json").readText() == "[")
            addProperty("allFilesByteIdentical", before == f.hashes())
        })
    }
    val family = WorkspaceReferenceFixture("branches")
    val branchReply = family.request("GET", "/api/chats/${family.original}/branches")
    results.add(JsonObject().apply { addProperty("case", "branches"); addProperty("status", branchReply.status)
        add("response", JsonInput.objectFrom(branchReply.body.toByteArray())) })
    check(branchReply.status==503)
    val independent = WorkspaceReferenceFixture("partial-readers")
    val search = independent.request("POST", "/api/chats/search", """{"query":"notpresent","archived":false}""")
    results.add(JsonObject().apply { addProperty("case", "search"); addProperty("status", search.status)
        add("response", JsonInput.objectFrom(search.body.toByteArray())) })
    val activity = ActivityRoutes.view(independent.identity, ActivityStore(), independent.store, independent.files)
    results.add(JsonObject().apply { addProperty("case", "activity"); addProperty("status", activity.status)
        add("response", JsonInput.objectFrom(activity.body.toByteArray())) })
    check(search.status==503 && activity.status==503)
    println("Workspace reference safety passed:3 rejected mutations preserve all bytes;3 complete readers refuse partial data")
}
