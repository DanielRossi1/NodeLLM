package nodellm.gateway

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import nodellm.core.*

/** Native-only client keys and global queue management. */
internal class ClientAdminRoutes(private val keys: KeyRegistry, private val engine: JobEngine, private val purges: UserPurge? = null) {
    fun handle(master: Identity, method: String, path: String, body: ByteArray): Reply? = when {
        path == "/api/admin/queue" && method == "GET" -> Reply.json(200, mapOf("jobs" to engine.adminJobs(master, Channel.NATIVE)))
        path.startsWith("/api/admin/queue/") && method == "DELETE" ->
            Reply.json(200, mapOf("cancelled" to engine.adminCancel(master, Channel.NATIVE, path.removePrefix("/api/admin/queue/"))))
        path == "/api/admin/clients" && method == "GET" -> { purges?.resume(master, Channel.NATIVE); Reply.json(200, mapOf("clients" to
            keys.details(master, Channel.NATIVE).map { (identity, settings) ->
                mapOf("id" to identity.clientId, "userId" to identity.userId, "name" to (settings.label ?: identity.userId),
                    "scopes" to identity.scopes, "settings" to settings, "level" to PriorityLevel.of(settings.priority).name,
                    "status" to keys.status(identity)?.name, "active" to keys.active(identity))
            })) }
        path == "/api/admin/clients" && method == "POST" -> createKey(master, body)
        path.startsWith("/api/admin/clients/") && path.count { it == '/' } == 5 && method == "POST" -> {
            val id = path.removePrefix("/api/admin/clients/").substringBefore('/')
            when (path.substringAfterLast('/')) {
                "suspend" -> { keys.suspend(master, Channel.NATIVE, id, true); Reply.json(200, mapOf("status" to "SUSPENDED")) }
                "resume" -> { keys.suspend(master, Channel.NATIVE, id, false); Reply.json(200, mapOf("status" to "ACTIVE")) }
                "forget" -> forget(master, id, body)
                else -> null
            }
        }
        path.startsWith("/api/admin/clients/") && path.count { it == '/' } == 4 -> {
            val id = path.removePrefix("/api/admin/clients/")
            when (method) {
                "DELETE" -> Reply.json(200, mapOf("revoked" to keys.revoke(master, Channel.NATIVE, id)))
                "PATCH" -> { keys.configure(master, Channel.NATIVE, id, settings(allowedOnly(body, settingKeys))); Reply.json(200, mapOf("saved" to true)) }
                else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
            }
        }
        else -> null
    }

    /** `attachToUser` is the explicit "same person, another device" choice; a duplicate name without it is a 409. */
    private fun createKey(master: Identity, body: ByteArray): Reply {
        val data = allowedOnly(body, settingKeys + setOf("userId", "attachToUser"))
        val name = text(data, "userId").trim().ifEmpty { throw InvalidField("\"userId\" must not be empty.", "userId") }
        val attach = data.get("attachToUser")?.let { text(data, "attachToUser").trim() }
        val create = { keys.issue(master, Channel.NATIVE, name, Scopes.user, settings(data), attach) }
        return try {
            val key = purges?.issue(attach, create) ?: create()
            Reply.json(201, mapOf("id" to key.id, "name" to name, "secret" to key.secret))
        } catch (error: ClientNameTaken) {
            // The owner's userId lets the UI attach to exactly that user, without trusting its cached list.
            Reply.json(409, mapOf("code" to "CLIENT_NAME_TAKEN", "message" to error.message, "existingUserId" to error.existingUserId))
        }
        catch (error: ClientAttachRefused) { Reply.error(400, "ATTACH_TARGET_INVALID", error.message!!) }
        catch (error: PurgeRefused) { Reply.error(error.status, error.code, error.message!!) }
    }

    /**
     * A purge needs a revoked or expired key and runs as one locked step (see [UserPurge]): the data is erased and the key
     * forgotten together, or nothing is deleted. A plain forget keeps the user's data.
     */
    private fun forget(master: Identity, id: String, body: ByteArray): Reply {
        val owner = keys.details(master, Channel.NATIVE).firstOrNull { it.first.clientId == id }?.first
            ?: return Reply.error(404, "CLIENT_NOT_FOUND", "Key not found.")
        val purge = purgeRequested(body)
        if (purge) {
            val service = purges ?: return Reply.error(503, "USER_DATA_UNAVAILABLE", "Deleting user data is unavailable on this node. Nothing was deleted.")
            return try {
                if (service.purge(master, Channel.NATIVE, owner)) Reply.json(200, mapOf("forgotten" to true, "dataDeleted" to true))
                else Reply.error(404, "CLIENT_NOT_FOUND", "Key not found.")
            } catch (refused: PurgeRefused) { Reply.error(refused.status, refused.code, refused.message!!) }
        }
        return if (keys.forget(master, Channel.NATIVE, id)) Reply.json(200, mapOf("forgotten" to true, "dataDeleted" to false))
            else Reply.error(404, "CLIENT_NOT_FOUND", "Key not found.")
    }

    /** An empty body (older clients) means forget only; the option must be an explicit boolean. */
    private fun purgeRequested(body: ByteArray): Boolean {
        if (body.isEmpty()) return false
        val value = JsonFields(body, emptySet(), setOf("purgeData")).data.get("purgeData") ?: return false
        require(value.isJsonPrimitive && value.asJsonPrimitive.isBoolean) { "purgeData must be true or false." }
        return value.asBoolean
    }

    /** Parses the body as one JSON object whose keys are all in [allowed]; an unknown key is named. */
    private fun allowedOnly(body: ByteArray, allowed: Set<String>): JsonObject =
        JsonInput.objectFrom(body).also { Field.onlyKeys(it, allowed) }

    /** Every key setting, validated field by field: each failure names the field and the rule the form must meet. */
    private fun settings(data: JsonObject): ClientSettings {
        val expiresAt = WholeNumber.long(required(data, "expiresAt", "Send a Unix time in milliseconds, or 0 for a key that never expires."), "expiresAt")
        if (expiresAt < 0) throw InvalidField("\"expiresAt\" must be 0 or a Unix time in milliseconds.", "expiresAt")
        val maximum = Field.inRange("maximumTokens", WholeNumber.long(required(data, "maximumTokens", "Send the output tokens per request, from 1 to 2048."), "maximumTokens"), 1L..2048L)
        return ClientSettings(expiresAt = expiresAt, priority = priority(data), maximumTokens = maximum.toInt(),
            dailyTokenLimit = Field.inRange("dailyTokenLimit", WholeNumber.long(required(data, "dailyTokenLimit", "Send the daily output token budget, from 1 to 100000000."), "dailyTokenLimit"), 1L..100_000_000L))
            .also { it.validate() }
    }

    /** LOW, NORMAL or HIGH as text; letter case does not matter. Numbers and other levels are refused by name. */
    private fun priority(data: JsonObject): Int {
        val element = required(data, "priority", "Use LOW, NORMAL or HIGH.")
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString)
            throw InvalidField("\"priority\" must be LOW, NORMAL or HIGH, written as text. Letter case does not matter.", "priority")
        return PriorityLevel.entries.firstOrNull { it.name.equals(element.asString, ignoreCase = true) }?.weight
            ?: throw InvalidField("\"priority\" must be LOW, NORMAL or HIGH. Letter case does not matter.", "priority")
    }

    private fun required(data: JsonObject, name: String, rule: String): JsonElement =
        data.get(name)?.takeUnless { it.isJsonNull } ?: throw InvalidField("\"$name\" is required. $rule", name)

    private fun text(data: JsonObject, name: String): String {
        val element = required(data, name, "Send text.")
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) throw InvalidField("\"$name\" must be text.", name)
        if (element.asString.length > KeyNames.MAX_LENGTH) throw InvalidField("\"$name\" must be at most ${KeyNames.MAX_LENGTH} characters.", name)
        return element.asString
    }

    companion object {
        private val settingKeys = setOf("priority", "maximumTokens", "dailyTokenLimit", "expiresAt")
    }
}
