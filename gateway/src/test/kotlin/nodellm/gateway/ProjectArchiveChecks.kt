package nodellm.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.util.Base64
import java.util.zip.ZipInputStream

/** Export, import, duplication and rename through the routes; owner isolation; sessions and atomic commit. */
fun main() {
    val root = File.createTempFile("project-archive-", "", File(System.getProperty("java.io.tmpdir"))).apply { delete(); mkdirs() }
    try {
        val workspace = UserWorkspace(root)
        fun call(user: String, method: String, path: String, body: String = "{}") = workspace.projectRoute(user, method, path, body.toByteArray())!!
        fun json(reply: Reply) = JsonParser.parseString(reply.body).asJsonObject
        fun create(user: String, title: String): String = json(call(user, "POST", "/api/projects", JsonObject().apply { addProperty("title", title) }.toString())).get("id").asString
        fun write(user: String, id: String, path: String, content: String) {
            call(user, "POST", "/api/projects/$id/files/write", JsonObject().apply { addProperty("path", path); addProperty("content", content); addProperty("expectedVersion", 0) }.toString())
        }
        fun read(user: String, id: String, path: String): String =
            json(call(user, "POST", "/api/projects/$id/files/read", JsonObject().apply { addProperty("path", path) }.toString())).get("content").asString
        fun titles(user: String): List<String> = json(call(user, "GET", "/api/projects")).getAsJsonArray("projects").map { it.asJsonObject.get("title").asString }

        // Round trip: all files, the project memory file and non-ASCII names and text survive export and import.
        val source = create("alice", "Round trip")
        val contents = mapOf("AGENTS.md" to "# Notes\n- Use città and ✓\n", "src/main.py" to "print('ciao')\n", "docs/naïve 🚀.md" to "emoji 🚀 àèì")
        contents.forEach { (path, text) -> write("alice", source, path, text) }
        val archive = exportBytes(::call, "alice", source)
        check(exportBytes(::call, "alice", source).contentEquals(archive)) { "The same project must export the same bytes" }
        val names = ZipInputStream(archive.inputStream()).use { zip -> generateSequence { zip.nextEntry }.map { it.name }.toList() }
        check(names == contents.keys.sorted()) { "Archive entries must be the project files, sorted: $names" }
        val imported = importArchive(::call, "alice", "Imported", archive)
        check(imported.get("title").asString == "Imported" && imported.get("id").asString != source) { "Import must create a new project" }
        val importedId = imported.get("id").asString
        contents.forEach { (path, text) -> check(read("alice", importedId, path) == text) { "Imported $path differs" } }
        check(titles("alice").containsAll(listOf("Round trip", "Imported"))) { "Both projects must be listed" }

        // Duplicate: the copy keeps the files, gets " (copy)" unless a title is given, and the source is untouched.
        val copy = json(call("alice", "POST", "/api/projects/$source/duplicate"))
        check(copy.get("title").asString == "Round trip (copy)" && copy.get("id").asString != source) { "Default duplicate title" }
        check(read("alice", copy.get("id").asString, "src/main.py") == "print('ciao')\n") { "Duplicate must keep file content" }
        val named = json(call("alice", "POST", "/api/projects/$source/duplicate", """{"title":"Named copy"}"""))
        check(named.get("title").asString == "Named copy") { "Duplicate with a title" }

        // Rename of an existing project keeps its files and id.
        val renamed = json(call("alice", "PATCH", "/api/projects/$source", """{"title":"Renamed"}"""))
        check(renamed.get("title").asString == "Renamed" && read("alice", source, "AGENTS.md") == contents.getValue("AGENTS.md")) { "Rename keeps files" }

        // Owner isolation: another user cannot export, duplicate, upload to, commit or close alice's sessions.
        check(runCatching { call("bob", "GET", "/api/projects/$source/archive") }.exceptionOrNull() is NoSuchElementException) { "Bob exports Alice's project" }
        check(runCatching { call("bob", "POST", "/api/projects/$source/duplicate") }.exceptionOrNull() is NoSuchElementException) { "Bob duplicates Alice's project" }
        val session = json(call("alice", "GET", "/api/projects/$source/archive")).get("id").asString
        check(runCatching { call("bob", "GET", "/api/projects/archives/$session/chunks/0") }.exceptionOrNull() is NoSuchElementException) { "Bob reads Alice's export" }
        check(runCatching { call("bob", "DELETE", "/api/projects/archives/$session") }.exceptionOrNull() is NoSuchElementException) { "Bob closes Alice's export" }
        check(json(call("alice", "GET", "/api/projects/archives/$session/chunks/0")).get("done").asBoolean) { "Alice keeps her export after Bob's attempt" }
        call("alice", "DELETE", "/api/projects/archives/$session")
        val uploadId = json(call("alice", "POST", "/api/projects/imports", """{"title":"Upload","bytes":3,"sha256":"${sha256Hex("abc".toByteArray())}"}""")).get("id").asString
        check(runCatching { call("bob", "POST", "/api/projects/imports/$uploadId/chunks", chunkBody(0, "abc")) }.exceptionOrNull() is NoSuchElementException) { "Bob appends to Alice's import" }
        check(runCatching { call("bob", "POST", "/api/projects/imports/$uploadId/commit") }.exceptionOrNull() is NoSuchElementException) { "Bob commits Alice's import" }

        // Protocol errors are explicit: a wrong offset is a conflict; a third open session for one owner is busy.
        check(call("alice", "POST", "/api/projects/imports/$uploadId/chunks", chunkBody(2, "c")).status == 409) { "Wrong offset must be 409" }
        val secondId = json(call("alice", "POST", "/api/projects/imports", """{"title":"Second","bytes":3,"sha256":"${sha256Hex("abc".toByteArray())}"}""")).get("id").asString
        check(call("alice", "POST", "/api/projects/imports", """{"title":"Third","bytes":3,"sha256":"${sha256Hex("abc".toByteArray())}"}""").status == 409) { "Third session must be busy" }
        check(runCatching { call("alice", "GET", "/api/projects/archives/$session/chunks/0") }.exceptionOrNull() is NoSuchElementException) { "A closed export is gone" }
        call("alice", "DELETE", "/api/projects/imports/$uploadId")
        call("alice", "DELETE", "/api/projects/imports/$secondId")

        // A hostile archive creates nothing: the project list is unchanged after the refused commit.
        val before = titles("alice").size
        val refused = importArchive(::call, "alice", "Bad", zipOf(listOf("../escape.txt" to "x".toByteArray())))
        check(refused.isEmpty) { "Unsafe archive must be refused" }
        check(titles("alice").size == before) { "Refused import created a project" }
        // Atomic create: when the project index cannot be written, every record already written is removed.
        val stored = HashMap<String, JsonObject>()
        val failing = ProjectCatalog({ _, name -> stored[name] }, { _, name, value -> if (name == "projects") throw java.io.IOException("disk full"); stored[name] = value.deepCopy() },
            { _, name -> stored.remove(name) }, { 1000L })
        check(runCatching { failing.createFrom("alice", "Atomic", listOf(ArchivedFile("a.txt", "x"), ArchivedFile("b.txt", "y"))) }.exceptionOrNull() is java.io.IOException) { "The index failure must surface" }
        check(stored.isEmpty()) { "A failed import must leave no records: ${stored.keys}" }
        println("Project archive checks passed: round trip, duplicate, rename, owner isolation, session limits and atomic refusal")
    } finally { root.deleteRecursively() }
}

private fun chunkBody(offset: Int, text: String) = JsonObject().apply {
    addProperty("offset", offset); addProperty("base64", Base64.getEncoder().encodeToString(text.toByteArray()))
}.toString()

private fun exportBytes(call: (String, String, String, String) -> Reply, user: String, project: String): ByteArray {
    val session = JsonParser.parseString(call(user, "GET", "/api/projects/$project/archive", "{}").body).asJsonObject
    val id = session.get("id").asString
    val encoded = StringBuilder()
    var offset = 0
    while (true) {
        val chunk = JsonParser.parseString(call(user, "GET", "/api/projects/archives/$id/chunks/$offset", "{}").body).asJsonObject
        encoded.append(chunk.get("base64").asString)
        offset = chunk.get("next").asInt
        if (chunk.get("done").asBoolean) break
    }
    call(user, "DELETE", "/api/projects/archives/$id", "{}")
    val bytes = Base64.getDecoder().decode(encoded.toString())
    check(bytes.size == session.get("bytes").asInt && sha256Hex(bytes) == session.get("sha256").asString) { "Export size or checksum mismatch" }
    return bytes
}

/** Uploads [bytes] in chunks and commits; a refused commit returns an empty JsonObject with the error status. */
private fun importArchive(call: (String, String, String, String) -> Reply, user: String, title: String, bytes: ByteArray): JsonObject {
    val opened = JsonParser.parseString(call(user, "POST", "/api/projects/imports", JsonObject().apply {
        addProperty("title", title); addProperty("bytes", bytes.size); addProperty("sha256", sha256Hex(bytes))
    }.toString()).body).asJsonObject
    val id = opened.get("id").asString
    var offset = 0
    while (offset < bytes.size) {
        val end = minOf(bytes.size, offset + ProjectTransfers.CHUNK_BYTES)
        val next = JsonParser.parseString(call(user, "POST", "/api/projects/imports/$id/chunks", JsonObject().apply {
            addProperty("offset", offset); addProperty("base64", Base64.getEncoder().encodeToString(bytes.copyOfRange(offset, end)))
        }.toString()).body).asJsonObject.get("next").asInt
        offset = next
    }
    val reply = call(user, "POST", "/api/projects/imports/$id/commit", "{}")
    if (reply.status != 201) return JsonObject()
    return JsonParser.parseString(reply.body).asJsonObject
}
