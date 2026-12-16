package nodellm.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import nodellm.core.*

/** Untrusted whole-number fields: 1.5, 1e30 and "5" are client errors (400) that name the field, never 503. */
fun main() {
    val badValues = listOf("1.5", "1e30", "\"5\"", "null", "true", "{}", "[1]")
    for (bad in badValues) {
        val error = runCatching { WholeNumber.long(JsonParser.parseString(bad), "maximumBytes") }.exceptionOrNull()
        check(error is InvalidField && error.message!!.contains("\"maximumBytes\"")) { "long $bad: $error" }
        val intError = runCatching { WholeNumber.int(JsonParser.parseString(bad), "contextSize") }.exceptionOrNull()
        check(intError is InvalidField && intError.message!!.contains("\"contextSize\"")) { "int $bad: $intError" }
    }
    check(runCatching { WholeNumber.long(null, "expectedVersion") }.exceptionOrNull() is InvalidField)
    check(runCatching { WholeNumber.int(JsonParser.parseString("2147483648"), "contextSize") }.exceptionOrNull() is InvalidField)
    check(WholeNumber.long(JsonParser.parseString("-7"), "x") == -7L && WholeNumber.int(JsonParser.parseString("4096"), "x") == 4096)
    // Regression: a fraction was reported with the Long range message; it must say the value is not a whole number.
    for (fraction in listOf("1.5", "0.001")) {
        val message = runCatching { WholeNumber.long(JsonParser.parseString(fraction), "tokens") }.exceptionOrNull()?.message.orEmpty()
        check(message.contains("\"tokens\" must be a whole number.") && !message.contains("from")) { "fraction $fraction message: $message" }
    }

    // Shared readers reject the same inputs: JsonFields must not keep a private copy of the rule.
    val fields = JsonFields("""{"bytes":1e30}""".toByteArray(), setOf("bytes"))
    check(runCatching { fields.long("bytes") }.exceptionOrNull() is InvalidField)

    // Job envelope: the timeout is an HTTP-only field, invalid values name it.
    val job = runCatching { JobSubmission.parse("""{"timeoutMillis":1.5}""".toByteArray()) }.exceptionOrNull()
    check(job is InvalidField && job.message!!.contains("timeoutMillis")) { "job: $job" }

    // History format: a fractional or overflowing number is a client error, not an arithmetic failure (503).
    for (value in listOf("1.5", "1e30")) {
        val data = JsonParser.parseString("""{"version":$value}""").asJsonObject
        val error = runCatching { HistoryFormat.number(data, "version", 1, Long.MAX_VALUE) }.exceptionOrNull()
        check(error is InvalidField && error.message!!.contains("\"version\"")) { "history $value: $error" }
    }
    check(runCatching { HistoryFormat.number(JsonParser.parseString("""{"version":"5"}""").asJsonObject, "version", 1, 9) }.exceptionOrNull() is InvalidField)
    check(HistoryFormat.number(JsonParser.parseString("""{"version":5}""").asJsonObject, "version", 1, 9) == 5L)

    // Route level: a paged chat rejects fractional, overflowing and string versions with 400 and the field name.
    val user = "whole-owner"
    val identity = Identity(user, "fixture", Role.USER, Scopes.user)
    val workspace = UserWorkspace()
    workspace.updateProfile(user, JsonObject().apply { addProperty("historyEnabled", true) })
    val id = workspace.createPaged(user, "Whole numbers").get("id").asString
    val routes = WorkspaceRoutes(workspace)
    for (bad in listOf("1.5", "1e30", "\"5\"")) {
        val reply = routes.handle(identity, "POST", "/api/chats/$id/detach", "application/json", """{"expectedVersion":$bad}""".toByteArray())!!
        check(reply.status == 400 && reply.body.contains("INVALID_WORKSPACE") && reply.body.contains("expectedVersion")) { "detach $bad: ${reply.status} ${reply.body}" }
    }
    check(workspace.chat(user, id) != null)

    // Stored metadata is damage, not a client error: it stays a record-invalid failure (503 WORKSPACE_DAMAGED).
    val memory = mutableMapOf<String, JsonObject>()
    val archive = PagedChatArchive({ _, name -> memory[name]?.deepCopy() }, { _, name, value -> memory[name] = value.deepCopy() },
        { _, name -> memory.remove(name); Unit }, { 1L })
    val header = archive.create("u", "Stored")
    val storedId = header.get("id").asString
    memory["$storedId.meta"]!!.addProperty("version", 1.5)
    val stored = runCatching { archive.archive("u", storedId, true) }.exceptionOrNull()
    check(stored is WorkspaceRecordInvalid) { "stored version: $stored" }

    // Archiving a paged chat with an explicit version refuses a stale client instead of overwriting newer work.
    val versioned = archive.create("u", "Versioned")
    val versionedId = versioned.get("id").asString
    check(versioned.get("version").asLong == 1L)
    check(runCatching { archive.archive("u", versionedId, true, expected = 0) }.exceptionOrNull() is ChatVersionConflict)
    val archived = archive.archive("u", versionedId, true, expected = 1)
    check(archived.get("version").asLong == 2L && archived.get("archived").asBoolean)
    val archivedReply = routes.handle(identity, "PATCH", "/api/chats/$id", "application/json", """{"archived":true,"expectedVersion":1}""".toByteArray())!!
    check(archivedReply.status == 200) { "archive with expected version: ${archivedReply.status} ${archivedReply.body}" }
    val staleReply = routes.handle(identity, "PATCH", "/api/chats/$id", "application/json", """{"archived":false,"expectedVersion":1}""".toByteArray())!!
    check(staleReply.status == 409 && staleReply.body.contains("CHAT_CHANGED")) { "stale archive version: ${staleReply.status} ${staleReply.body}" }
    val badVersion = routes.handle(identity, "PATCH", "/api/chats/$id", "application/json", """{"archived":false,"expectedVersion":1.5}""".toByteArray())!!
    check(badVersion.status == 400 && badVersion.body.contains("expectedVersion")) { "fractional archive version: ${badVersion.status} ${badVersion.body}" }
    val unversioned = routes.handle(identity, "PATCH", "/api/chats/$id", "application/json", """{"archived":false}""".toByteArray())!!
    check(unversioned.status == 200 && workspace.chat(user, id)!!.get("archived").asBoolean == false) { "legacy archive body without version still works" }

    // Saved library index: a fractional count is an invalid index, which is preserved, not an arithmetic failure.
    val index = """[{"id":"${java.util.UUID.randomUUID()}","name":"a.txt","characters":1.5,"addedAt":1}]""".toByteArray()
    check(runCatching { KnowledgeIndexInvalid.parse(index) }.exceptionOrNull() is KnowledgeIndexInvalid)

    println("Whole-number checks passed: 1.5, 1e30, string and absent values -> InvalidField naming the field (400 at routes); stored damage stays WorkspaceRecordInvalid")
}
