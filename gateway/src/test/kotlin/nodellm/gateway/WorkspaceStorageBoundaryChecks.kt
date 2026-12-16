package nodellm.gateway

import com.google.gson.*
import nodellm.core.*
import java.io.File
import java.io.IOException
import java.io.UncheckedIOException
import java.security.MessageDigest
import java.util.UUID

fun main() {
    var checks = 0
    fun verify(value: Boolean) { check(value); checks++ }
    fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    for (fault in listOf(IOException("io"), UncheckedIOException(IOException("io")), SecurityException("denied"),
        NullPointerException("unexpected"), IllegalArgumentException("unexpected"), IllegalStateException("unexpected"),
        ArithmeticException("unexpected"), AssertionError("fatal"))) {
        verify(runCatching { WorkspaceListing.scan(listOf("record")) { throw fault } }.exceptionOrNull() === fault)
    }
    val listing = WorkspaceListing.scan(listOf("record")) { throw WorkspaceRecordInvalid() }
    verify(listing.readable.isEmpty() && listing.unreadable == listOf("record"))
    val unexpected = NullPointerException("unexpected validator fault")
    verify(runCatching { WorkspaceRecordInvalid.checked<Unit> { throw unexpected } }.exceptionOrNull() === unexpected)
    for (schema in listOf(IllegalArgumentException("schema"), IllegalStateException("shape"), ArithmeticException("fraction"), JsonSyntaxException("JSON"))) {
        verify(runCatching { WorkspaceRecordInvalid.checked<Unit> { throw schema } }.exceptionOrNull() is WorkspaceRecordInvalid)
    }
    val identity = Identity("owner", "fixture", Role.USER, Scopes.user)
    fun root(name: String) = File(WorkspaceStorageFixture.root, name).apply { check(!exists()); check(mkdirs()) }
    fun folder(base: File) = base.resolve(hash(identity.userId.toByteArray()))
    fun hashes(base: File) = folder(base).listFiles()!!.associate { it.name to hash(it.readBytes()) }
    fun request(routes: WorkspaceRoutes, method: String, path: String, body: String = "{}", user: Identity = identity) =
        routes.handle(user, method, path, "application/json", body.toByteArray())!!
    for ((index, invalid) in listOf("{}", """{"ids":null}""", """{"ids":[1]}""", """{"ids":["bad"]}""").withIndex()) {
        val dir = root("index-$index"); val store = UserWorkspace(dir); val routes = WorkspaceRoutes(store)
        store.createPaged("owner", "Readable chat")
        check(request(routes, "POST", "/api/projects", """{"title":"Project"}""").status == 201)
        folder(dir).resolve("projects.json").writeText(invalid)
        val before = hashes(dir)
        verify(request(routes, "GET", "/api/projects").status == 503)
        verify(request(routes, "POST", "/api/projects", """{"title":"Extra"}""").status == 503)
        verify(request(routes, "GET", "/api/chats").status == 200)
        verify(request(routes, "GET", "/api/projects", user = identity.copy(userId = "other")).status == 200)
        verify(hashes(dir) == before)
    }
    val duplicate = UUID.randomUUID().toString()
    verify(runCatching { WorkspaceRecordInvalid.checked { WorkspaceSummary.projectIndex(JsonInput.objectFrom(
        """{"ids":["$duplicate","$duplicate"]}""".toByteArray())) } }.exceptionOrNull() is WorkspaceRecordInvalid)
    val pendingRoot = root("pending"); val pending = UserWorkspace(pendingRoot)
    val pendingFolder = folder(pendingRoot).apply { check(mkdirs()) }
    val pendingId = UUID.randomUUID().toString()
    pendingFolder.resolve("$pendingId.meta.partial").writeText("[")
    val pendingBefore = hashes(pendingRoot)
    verify(pending.count("owner") == 1 && pending.listing("owner").unreadable == listOf(pendingId))
    verify(hashes(pendingRoot) == pendingBefore)
    val deniedRoot = root("directory-is-file"); val deniedFolder = folder(deniedRoot)
    deniedFolder.writeText("retained bytes")
    val denied = UserWorkspace(deniedRoot)
    verify(runCatching { denied.list("owner") }.exceptionOrNull() is IOException)
    verify(deniedFolder.readText() == "retained bytes")
    for (field in listOf("version", "refs", "sizes")) {
        val dir = root("manifest-$field"); val store = UserWorkspace(dir); val routes = WorkspaceRoutes(store)
        val good = store.createPaged("owner", "Readable").get("id").asString
        val bad = store.createPaged("owner", "Damaged").get("id").asString
        val file = folder(dir).resolve("$bad.meta.json")
        file.writeText(JsonInput.objectFrom(file.readBytes()).apply { remove(field) }.toString())
        val before = hashes(dir); val result = JsonInput.objectFrom(request(routes, "GET", "/api/chats").body.toByteArray())
        verify(result.getAsJsonArray("chats").single().asJsonObject.get("id").asString == good)
        verify(result.getAsJsonArray("unreadable").single().asString == bad)
        verify(request(routes, "GET", "/api/chats/$bad").status == 503)
        verify(request(routes, "POST", "/api/history/export").status == 503)
        verify(hashes(dir) == before)
    }
    val rowRoot = root("row-corrupt"); val rowStore = UserWorkspace(rowRoot); val rowRoutes = WorkspaceRoutes(rowStore)
    rowStore.createPaged("owner", "Readable")
    val chat = rowStore.createPaged("owner", "Damaged row"); val id = chat.get("id").asString
    rowStore.appendRows("owner", id, chat.get("version").asLong, listOf(JsonObject().apply { addProperty("type", "user"); addProperty("text", "Saved") }))
    val meta = JsonInput.objectFrom(folder(rowRoot).resolve("$id.meta.json").readBytes())
    folder(rowRoot).resolve(meta.getAsJsonArray("refs").single().asString + ".json").writeText("[")
    val rowBefore = hashes(rowRoot)
    verify(request(rowRoutes, "GET", "/api/chats").status == 200)
    verify(request(rowRoutes, "POST", "/api/history/export").status == 503)
    // A damaged chat is skipped by search, so one bad record never fails the whole search.
    val search = request(rowRoutes, "POST", "/api/chats/search", """{"query":"absentneedle","archived":false}""")
    verify(search.status == 200 && !search.body.contains(id))
    verify(hashes(rowRoot) == rowBefore)
    println(JsonObject().apply { addProperty("passed", true); addProperty("assertions", checks)
        addProperty("typedCorruptionOnly", true); addProperty("unexpectedFaultsVisible", true)
        addProperty("sharedIndexFailsClosed", true); addProperty("rowCorruptionDoesNotBecomeCompleteBackup", true)
        addProperty("scope", "Metadata listing survives; body search skips a chat whose rows are unreadable and never reports it as a match.") })
}
