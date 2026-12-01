package nodellm.gateway

import com.google.gson.*
import nodellm.core.*
import java.io.File
import java.security.MessageDigest
import java.util.UUID

fun main() {
    var checks = 0
    fun verify(value: Boolean) { check(value); checks++ }
    for (action in listOf("delete", "remove-exchange")) {
        val f = WorkspaceReferenceFixture("no-attachments-$action", withAttachment = false)
        val before = f.hashes()
        val result = runCatching {
            if (action == "delete") f.store.delete(f.user, f.original)
            else f.store.removeExchange(f.user, f.original, 2, 0)
        }
        verify(result.exceptionOrNull() is WorkspaceUnreadable)
        verify(before == f.hashes())
        verify(f.folder.resolve("${f.original}.title.json").isFile)
    }
    val healthy = WorkspaceReferenceFixture("healthy-final-reference", damage = false)
    healthy.store.delete(healthy.user, healthy.original)
    verify(healthy.files.get(healthy.user, healthy.attachment.id) != null)
    verify(healthy.folder.resolve("${healthy.original}.title.json").isFile)
    verify(healthy.store.chat(healthy.user, healthy.branch)!!.get("title").asString == "Shared family title")
    healthy.store.delete(healthy.user, healthy.branch)
    verify(healthy.files.get(healthy.user, healthy.attachment.id) == null)
    verify(!healthy.folder.resolve("${healthy.original}.title.json").exists())
    verify(healthy.store.list(healthy.user).isEmpty())
    val reopened = WorkspaceReferenceFixture("new-chat-reopened")
    val beforeBad = reopened.folder.resolve("${reopened.branch}.meta.json").readBytes()
    val fresh = UserWorkspace(reopened.root.resolve("chats"), reopened.files)
    val created = fresh.createPaged(reopened.user, "New independent conversation")
    verify(created.get("title").asString == "New independent conversation")
    verify(fresh.count(reopened.user) == 3 && fresh.listing(reopened.user).readable.size == 2)
    verify(runCatching { fresh.list(reopened.user) }.exceptionOrNull() is WorkspaceUnreadable)
    verify(reopened.folder.resolve("${reopened.branch}.meta.json").readBytes().contentEquals(beforeBad))
    val routes = WorkspaceRoutes(fresh)
    val listed = routes.handle(reopened.identity, "GET", "/api/chats", null, byteArrayOf())!!
    verify(listed.status == 200)
    verify(JsonInput.objectFrom(listed.body.toByteArray()).getAsJsonArray("unreadable").single().asString == reopened.branch)
    val root = File(WorkspaceStorageFixture.root, "shared-index").apply { check(!exists()); check(mkdirs()) }
    val store = UserWorkspace(root); val api = WorkspaceRoutes(store)
    val user = "owner"; val identity = Identity(user, "fixture", Role.USER, Scopes.user)
    fun request(method: String, path: String, body: String = "{}") =
        api.handle(identity, method, path, "application/json", body.toByteArray())!!
    val project = JsonInput.objectFrom(request("POST", "/api/projects", """{"title":"Work"}""").body.toByteArray()).get("id").asString
    val linked = store.createPaged(user, "Linked", projectId = project).get("id").asString
    val plain = store.createPaged(user, "Plain").get("id").asString
    val owner = MessageDigest.getInstance("SHA-256").digest(user.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    val folder = root.resolve(owner); folder.resolve("projects.json").writeText("[")
    fun bytes() = folder.listFiles()!!.associate { it.name to it.readBytes().toList() }
    val before = bytes()
    verify(runCatching { store.listing(user) }.exceptionOrNull() is WorkspaceIndexInvalid)
    val chats = request("GET", "/api/chats")
    verify(chats.status == 503 && JsonInput.objectFrom(chats.body.toByteArray()).get("message").asString.startsWith("Shared workspace"))
    verify(request("GET", "/api/chats/$plain").status == 200)
    verify(request("GET", "/api/chats/$linked").status == 503)
    verify(request("GET", "/api/projects").status == 503)
    verify(bytes() == before)
    val first = UUID.randomUUID().toString(); val bad = UUID.randomUUID().toString()
    val index = JsonObject().apply { add("ids", JsonArray().apply { add(first); add(bad) }) }
    val good = JsonObject().apply {
        addProperty("id", first); addProperty("title", "Readable project")
        addProperty("createdAt", 1); addProperty("updatedAt", 1); add("files", JsonArray())
    }
    val catalog = ProjectCatalog({ _, name -> when (name) { "projects" -> index; "project.$first" -> good.deepCopy(); else -> null } },
        { _, _, _ -> error("Unexpected write") }, { _, _ -> error("Unexpected deletion") }, { 1L })
    verify(catalog.count(user) == 2 && catalog.listing(user).unreadable == listOf(bad))
    verify(runCatching { catalog.list(user) }.exceptionOrNull() is WorkspaceUnreadable)
    println(JsonObject().apply { addProperty("passed", true); addProperty("assertions", checks)
        addProperty("destructiveOperationsRequireCompleteInformation", true)
        addProperty("healthyFinalReferenceCleanupWorks", true); addProperty("newIndependentChatStillAllowed", true)
        addProperty("sharedIndexNotMisclassifiedAsIndividualCorruption", true) })
}
