package nodellm.gateway

import nodellm.core.Identity
import java.util.Base64

/** `/api/attachments…` for the caller's own files; identical on HTTPS and the native channel. */
class AttachmentRoutes(private val attachments: Attachments?) {
    companion object {
        private val CHUNK_PATH = Regex("/api/attachments/[0-9a-f-]{36}/content/\\d{1,12}")
        /** Chunk uploads are the only requests allowed above the usual 64 KiB body limit. */
        fun isChunk(method: String, path: String) = method == "PUT" && CHUNK_PATH.matches(path)
        /** A base64 chunk of at most 64 KiB of data (87 400 characters) plus its JSON wrapper fits in a 128 KiB body. */
        const val BASE64_CHARACTERS = 87_400
        const val CHUNK_BODY_BYTES = 131_072
        /** Raw octet-stream chunks (the browser upload) carry up to the size the node advertises: the default store chunk. */
        const val RAW_CHUNK_BYTES = 1 shl 20
        /** The same predicate decides how a chunk body is read and which body limit applies. */
        fun isRawContent(type: String?) = type?.substringBefore(';') == "application/octet-stream"
    }

    fun handle(identity: Identity, method: String, path: String, type: String?, body: ByteArray): Reply? {
        if (path != "/api/attachments" && !path.startsWith("/api/attachments/")) return null
        val service = attachments ?: return Reply.error(503, "ATTACHMENTS_UNAVAILABLE", "Attachments are unavailable on this node.")
        if ("inference:submit" !in identity.scopes) return Reply.error(403, "SCOPE_REQUIRED", "The key cannot use attachments.")
        val user = identity.userId
        val parts = path.removePrefix("/api/attachments").trim('/').split('/').filter { it.isNotEmpty() }
        return try {
            when {
                parts.isEmpty() && method == "GET" -> Reply.json(200, mapOf("attachments" to service.store.list(user).map(service::view),"limits" to service.store.limits))
                parts.isEmpty() && method == "POST" -> {
                    val fields = JsonFields(body, setOf("name", "bytes"), optional = setOf("sha256"))
                    val created = service.store.create(user, fields.string("name", 128), fields.long("bytes"),
                        if (fields.has("sha256")) fields.string("sha256", 64) else null)
                    Reply.json(201, mapOf("id" to created.id, "chunkBytes" to service.store.limits.chunkBytes))
                }
                parts.size == 1 && method == "GET" -> service.store.get(user, parts[0])?.let { Reply.json(200, service.view(it)) } ?: missing()
                parts.size == 2 && parts[1] == "image" && method == "GET" -> service.images.preview(user, parts[0])?.let { Reply.json(200, it) } ?: missing()
                parts.size == 1 && method == "DELETE" -> if (service.store.delete(user, parts[0])) Reply.json(200, mapOf("deleted" to true)) else missing()
                parts.size == 3 && parts[1] == "content" && method == "PUT" -> {
                    val data = if (isRawContent(type)) body
                        else Base64.getDecoder().decode(JsonFields(body, setOf("base64"), maximumBytes = CHUNK_BODY_BYTES).string("base64", BASE64_CHARACTERS))
                    Reply.json(200, service.view(service.store.append(user, parts[0], parts[2].toLong(), data)))
                }
                parts.size == 2 && parts[1] == "complete" && method == "POST" -> Reply.json(202, service.view(service.complete(user, parts[0])))
                else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Unsupported attachment operation.")
            }
        } catch (error: AttachmentQuota) { Reply.error(if (error.reason == AttachmentQuotaReason.FILE_SIZE) 413 else 507, "ATTACHMENT_QUOTA", error.message ?: "Attachment quota exceeded.")
        } catch (_: NoSuchElementException) { missing()
        } catch (error: IllegalStateException) { Reply.error(409, "ATTACHMENT_STATE", error.message ?: "Invalid attachment state.")
        } catch (error: IllegalArgumentException) { Reply.error(400, "INVALID_ATTACHMENT", error.message ?: "Invalid request.") }
    }
    private fun missing() = Reply.error(404, "ATTACHMENT_NOT_FOUND", "Attachment not found.")
}
