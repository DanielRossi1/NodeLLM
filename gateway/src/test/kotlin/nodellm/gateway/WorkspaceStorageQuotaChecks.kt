package nodellm.gateway

import com.google.gson.*
import nodellm.core.*
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

fun main() {
    var assertions = 0
    fun verify(value: Boolean) { check(value); assertions++ }
    fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    val memory = UserWorkspace(); val id = memory.createPaged("owner", "Healthy").get("id").asString
    val valid = memory.chat("owner", id)!!
    WorkspaceSummary.chat(id, valid)
    val mutations = listOf<Pair<String, JsonElement?>>(
        "updatedAt" to null, "updatedAt" to JsonPrimitive("bad"), "updatedAt" to JsonPrimitive(true),
        "updatedAt" to JsonPrimitive(1.25), "updatedAt" to JsonNull.INSTANCE,
        "title" to null, "title" to JsonPrimitive(""), "title" to JsonArray(),
        "archived" to null, "archived" to JsonPrimitive("false"),
        "familyId" to JsonPrimitive("bad"), "branchCreatedAt" to JsonPrimitive("bad"),
        "parentId" to JsonPrimitive("bad"), "projectId" to JsonPrimitive("bad"),
        "forkIndex" to JsonPrimitive(-1), "branchMode" to JsonPrimitive("bad"),
        "contextEdited" to JsonPrimitive("false"), "version" to null,
        "totalMessages" to JsonPrimitive(2049), "id" to JsonPrimitive(UUID.randomUUID().toString()))
    for ((key, value) in mutations) {
        val bad = valid.deepCopy().apply { if (value == null) remove(key) else add(key, value) }
        val listing = WorkspaceListing.scan(listOf("good", "bad")) { name ->
            (if (name == "good") valid else bad).deepCopy().also { WorkspaceRecordInvalid.checked { WorkspaceSummary.chat(id, it) } }
        }
        verify(listing.readable.size == 1 && listing.unreadable == listOf("bad"))
    }
    val before = valid.deepCopy()
    WorkspaceListing.scan(listOf(id)) { valid.deepCopy().also { WorkspaceRecordInvalid.checked { WorkspaceSummary.chat(id, it) } } }
    verify(valid == before)
    val io = IOException("synthetic storage fault")
    verify(runCatching { WorkspaceListing.scan(listOf(id)) { throw io } }.exceptionOrNull() === io)
    val fatal = AssertionError("synthetic programming fault")
    verify(runCatching { WorkspaceListing.scan(listOf(id)) { throw fatal } }.exceptionOrNull() === fatal)
    val projects = JsonObject().apply { add("ids", JsonArray().apply { repeat(32) { add(UUID.randomUUID().toString()) } }) }
    var metadataReads = 0
    val catalog = ProjectCatalog({ _, name -> if (name == "projects") projects else { metadataReads++; throw io } },
        { _, _, _ -> error("Unexpected write") }, { _, _ -> error("Unexpected removal") }, { 1L })
    verify(catalog.count("owner") == 32 && metadataReads == 0)
    verify(runCatching { catalog.create("owner", "Extra") }.exceptionOrNull() is ProjectLimit && metadataReads == 0)
    verify(runCatching { catalog.listing("owner") }.exceptionOrNull() === io)

    val root = File(WorkspaceStorageFixture.root, "chat-cap").apply { check(!exists()); check(mkdirs()) }
    val store = UserWorkspace(root, limits = HistoryLimits(maxChats = 100, maxRecords = 100)); val user = "owner"
    val identity = Identity(user, "fixture", Role.USER, Scopes.user); val routes = WorkspaceRoutes(store)
    fun folder(base: File) = base.resolve(sha(user.toByteArray()))
    fun hashes(base: File) = folder(base).listFiles()!!.associate { it.name to sha(it.readBytes()) }
    fun request(r: WorkspaceRoutes, method: String, path: String, body: String = "{}") =
        r.handle(identity, method, path, "application/json", body.toByteArray())!!
    val ids = (0 until 100).map { store.createPaged(user, "Conversation $it").get("id").asString }
    folder(root).resolve("${ids.last()}.meta.json").writeText("[")
    val initial = hashes(root)
    verify(store.count(user) == 100 && store.listing(user).readable.size == 99)
    verify(runCatching { store.createPaged(user, "Extra") }.isFailure)
    verify(runCatching { store.fork(user, ids.first(), 1, 0, "edit", "Extra") }.isFailure)
    verify(hashes(root) == initial)
    val direct = request(routes, "GET", "/api/chats/${ids.last()}")
    verify(direct.status >= 400)
    verify(request(routes, "POST", "/api/history/export").let {
        it.status == 503 && JsonInput.objectFrom(it.body.toByteArray()).get("error").asJsonObject.get("code").asString == "WORKSPACE_DAMAGED"
    })
    verify(hashes(root) == initial)
    fun portable(chats: JsonArray = JsonArray(), work: JsonArray = JsonArray()) = JsonObject().apply {
        addProperty("format", "nodellm-history"); addProperty("version", 1); addProperty("exportedAt", 1)
        addProperty("attachments", "notes-only"); add("chats", chats); add("projects", work)
    }
    val clean = UserWorkspace(); clean.createPaged(user, "Import copy")
    val cleanRoutes = WorkspaceRoutes(clean)
    val export = request(cleanRoutes, "POST", "/api/history/export")
    val exportId = JsonInput.objectFrom(export.body.toByteArray()).get("id").asString
    fun imported(r: WorkspaceRoutes, text: String): Int {
        val begin = request(r, "POST", "/api/history/import", JsonObject().apply {
            addProperty("bytes", text.toByteArray().size); addProperty("sha256", sha(text.toByteArray()))
        }.toString()); check(begin.status == 201)
        val key = JsonInput.objectFrom(begin.body.toByteArray()).get("id").asString
        check(request(r, "POST", "/api/history/transfers/$key/chunks", JsonObject().apply {
            addProperty("offset", 0); addProperty("text", text)
        }.toString()).status == 200)
        return request(r, "POST", "/api/history/transfers/$key/commit").status
    }
    verify(imported(routes, clean.historyBackup(user, exportId)) == 413)
    verify(hashes(root) == initial)
    val projectRoot = File(WorkspaceStorageFixture.root, "project-cap").apply { check(!exists()); check(mkdirs()) }
    val projectStore = UserWorkspace(projectRoot); val projectRoutes = WorkspaceRoutes(projectStore)
    val projectIds = (0 until 32).map {
        JsonInput.objectFrom(request(projectRoutes, "POST", "/api/projects", """{"title":"Project $it"}""").body.toByteArray()).get("id").asString
    }
    folder(projectRoot).resolve("project.${projectIds.last()}.json").writeText("[")
    val projectInitial = hashes(projectRoot)
    verify(request(projectRoutes, "POST", "/api/projects", """{"title":"Extra"}""").status == 413)
    val extra = JsonObject().apply { addProperty("id", UUID.randomUUID().toString()); addProperty("title", "Import"); add("files", JsonArray()) }
    verify(imported(projectRoutes, portable(work = JsonArray().apply { add(extra) }).toString()) == 413)
    verify(hashes(projectRoot) == projectInitial)
    println(JsonObject().apply { addProperty("assertions", assertions); addProperty("passed", true)
        addProperty("chatPhysicalQuota", 100); addProperty("projectPhysicalQuota", 32)
        addProperty("checkedIoPropagated", true); addProperty("silentPartialExportBlocked", true) })
}
