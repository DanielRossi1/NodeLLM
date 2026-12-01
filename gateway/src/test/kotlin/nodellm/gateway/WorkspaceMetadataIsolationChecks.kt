package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import nodellm.core.*
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Independent corrupt-file observations; all fixtures are private host files, never application data. */
private class Fixture(name: String) {
    val root = File(WorkspaceStorageFixture.root, name).apply { check(!exists()); check(mkdirs()) }
    val user = "owner"
    val store = UserWorkspace(root)
    val routes = WorkspaceRoutes(store)
    val identity = Identity(user, "fixture", Role.USER, Scopes.user)
    val folder = root.resolve(MessageDigest.getInstance("SHA-256").digest(user.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) })
    val good = store.createPaged(user, "Readable").get("id").asString
    fun request(method: String, path: String, body: String = "{}") =
        routes.handle(identity, method, path, "application/json", body.toByteArray())!!
    fun paged() = store.createPaged(user, "Damaged").get("id").asString
    fun legacy(): String = store.saveChat(user, null, JsonObject().apply {
        addProperty("title", "Legacy"); add("messages", JsonArray())
    }).get("id").asString
    fun project(): String {
        val reply = request("POST", "/api/projects", """{"title":"Work"}""")
        check(reply.status == 201)
        return JsonInput.objectFrom(reply.body.toByteArray()).get("id").asString
    }
    fun bytes() = folder.listFiles()!!.associate { it.name to
        MessageDigest.getInstance("SHA-256").digest(it.readBytes()).joinToString("") { b -> "%02x".format(b.toInt() and 255) } }
}

fun main() {
    val records = JsonArray()
    fun chatCase(name: String, damage: (Fixture) -> String) {
        val f = Fixture(name); val bad = damage(f); val before = f.bytes()
        val reply = f.request("GET", "/api/chats")
        val data = JsonInput.objectFrom(reply.body.toByteArray())
        check(before == f.bytes()) { "Listing changed files in $name" }
        check(reply.status==200)
        check(data.getAsJsonArray("chats").map { it.asJsonObject.get("id").asString }==listOf(f.good))
        check(data.getAsJsonArray("unreadable").map { it.asString }==if(name=="healthy")emptyList<String>() else listOf(bad))
        val other = f.routes.handle(f.identity.copy(userId = "other"), "GET", "/api/chats", null, byteArrayOf())!!
        check(other.status == 200 && JsonInput.objectFrom(other.body.toByteArray()).getAsJsonArray("chats").size() == 0)
        val row = JsonObject().apply {
            addProperty("case", name); addProperty("listStatus", reply.status)
            addProperty("filesUnchanged", true); addProperty("otherOwnerIsolated", true)
            addProperty("readableExpected", f.good); addProperty("damagedExpected", bad)
            add("response", data)
        }
        records.add(row)
    }
    chatCase("healthy") { it.good }
    chatCase("truncated_manifest") { f -> f.paged().also { f.folder.resolve("$it.meta.json").writeText("{\"id\":") } }
    chatCase("oversized_manifest") { f -> f.paged().also { f.folder.resolve("$it.meta.json").writeText(" ".repeat(524289)) } }
    chatCase("invalid_title_record") { f -> f.paged().also { id ->
        f.folder.resolve("$id.title.json").writeText(JsonObject().apply {
            addProperty("familyId", id); addProperty("title", ""); addProperty("version", 1)
        }.toString())
    } }
    for (kind in listOf("missing", "invalid")) chatCase("legacy_updatedAt_$kind") { f ->
        f.legacy().also { id ->
            val file = f.folder.resolve("$id.json")
            val obj = JsonInput.objectFrom(file.readBytes())
            if (kind == "missing") obj.remove("updatedAt") else obj.addProperty("updatedAt", "not-a-number")
            file.writeText(obj.toString())
        }
    }
    for (kind in listOf("truncated", "missing_updatedAt")) {
        val f = Fixture("project_$kind"); val keep = f.project(); val bad = f.project()
        val file = f.folder.resolve("project.$bad.json")
        if (kind == "truncated") file.writeText("[")
        else file.writeText(JsonInput.objectFrom(file.readBytes()).apply { remove("updatedAt") }.toString())
        val before = f.bytes(); val reply = f.request("GET", "/api/projects")
        check(reply.status==200)
        val listing=JsonInput.objectFrom(reply.body.toByteArray())
        check(listing.getAsJsonArray("projects").single().asJsonObject.get("id").asString==keep)
        check(listing.getAsJsonArray("unreadable").single().asString==bad)
        check(before == f.bytes())
        records.add(JsonObject().apply {
            addProperty("case", "project_$kind"); addProperty("listStatus", reply.status)
            addProperty("filesUnchanged", true); addProperty("readableExpected", keep); addProperty("damagedExpected", bad)
            add("response", JsonInput.objectFrom(reply.body.toByteArray()))
        })
    }
    val f = Fixture("export_truncated_manifest")
    val bad = f.paged(); f.folder.resolve("$bad.meta.json").writeText("[")
    val before = f.bytes(); val exported = f.request("POST", "/api/history/export")
    val row = JsonObject().apply {
        addProperty("case", "export_truncated_manifest"); addProperty("status", exported.status)
        add("response", JsonInput.objectFrom(exported.body.toByteArray()))
    }
    check(exported.status==503 && row.getAsJsonObject("response").get("code").asString=="WORKSPACE_DAMAGED")
    check(before == f.bytes()); row.addProperty("filesUnchanged", true); records.add(row)
    println("Workspace metadata isolation passed:9 cases, readable catalogs/owner scope/exact retained bytes/no partial export")
}
