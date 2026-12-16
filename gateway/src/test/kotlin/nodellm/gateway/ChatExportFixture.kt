package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.Identity
import nodellm.core.Role
import nodellm.core.Scopes
import java.security.MessageDigest

/** Exports one chat of [owner] through the history routes and returns the parsed backup document. */
internal fun backupChat(routes: WorkspaceRoutes, owner: String, id: String): JsonObject {
    val identity = Identity(owner, "fixture", Role.USER, Scopes.user)
    val exportReply = routes.handle(identity, "POST", "/api/history/export", "application/json", """{"chatId":"$id","versionOnly":true}""".toByteArray())!!
    check(exportReply.status < 300) { "Export started: ${exportReply.body}" }
    val transfer = JsonInput.objectFrom(exportReply.body.toByteArray(), HistoryFormat.MAX_BYTES).get("id").asString
    val buffer = StringBuilder(); var offset = 0
    do {
        val chunk = JsonInput.objectFrom(routes.handle(identity, "GET", "/api/history/transfers/$transfer/chunks/$offset", "application/json", ByteArray(0))!!.body.toByteArray(), HistoryFormat.MAX_BYTES)
        buffer.append(chunk.get("text").asString); offset = chunk.get("next").asInt
    } while (!chunk.get("done").asBoolean)
    routes.handle(identity, "DELETE", "/api/history/transfers/$transfer", "application/json", ByteArray(0))
    return HistoryJson.parse(buffer.toString()).also(HistoryFormat::validate)
}

/** Imports a backup document as [identity] through the history routes; the import must commit. */
internal fun importBackup(routes: WorkspaceRoutes, identity: Identity, data: JsonObject) {
    val text = data.toString()
    val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    val started = routes.handle(identity, "POST", "/api/history/import", "application/json", """{"bytes":${text.toByteArray().size},"sha256":"$hash"}""".toByteArray())!!
    check(started.status < 300) { "Import started: ${started.status} ${started.body}" }
    val startedData = JsonInput.objectFrom(started.body.toByteArray(), HistoryFormat.MAX_BYTES)
    check(startedData.has("id")) { "Import reply: ${started.body}" }
    val key = startedData.get("id").asString
    check(routes.handle(identity, "POST", "/api/history/transfers/$key/chunks", "application/json", JsonObject().apply { addProperty("offset", 0); addProperty("text", text) }.toString().toByteArray())!!.status < 300)
    check(routes.handle(identity, "POST", "/api/history/transfers/$key/commit", "application/json", "{}".toByteArray())!!.status < 300) { "Import committed" }
    routes.handle(identity, "DELETE", "/api/history/transfers/$key", "application/json", ByteArray(0))
}
