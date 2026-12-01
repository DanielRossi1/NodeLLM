package nodellm.gateway

import nodellm.core.Identity
import java.util.UUID

/** Optional correlation envelope for asynchronous APIs. A duplicate POST is never dispatched. */
internal class AdmissionRoutes(private val receipts: AdmissionReceipts = AdmissionReceipts()) {
    fun handle(identity: Identity, method: String, path: String, type: String?, body: ByteArray,
               dispatch: (ByteArray) -> Reply): Reply? {
        if (path.startsWith("/api/admissions/")) {
            if (method != "GET") return Reply.error(405,"METHOD_NOT_ALLOWED","Admission receipts are read-only.")
            if ("jobs:read" !in identity.scopes) return denied()
            val token = path.removePrefix("/api/admissions/")
            if (!valid(token)) return Reply.error(404,"ADMISSION_NOT_FOUND","Admission receipt unavailable.")
            return receipts.read(identity, token)
        }
        if (method != "POST" || path !in setOf("/api/jobs","/api/conversations/runs")) return null
        if (body.size > 65_536) return Reply.error(413,"BODY_TOO_LARGE","Request exceeds 64 KiB.")
        if (type?.substringBefore(';') != "application/json") return null
        val data = runCatching { JsonInput.objectFrom(body) }.getOrNull() ?: return null
        val value = data.remove("requestId") ?: return null
        if ("inference:submit" !in identity.scopes) return denied()
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString || !valid(value.asString))
            return Reply.error(400,"INVALID_REQUEST_ID","requestId must be a canonical lowercase UUID.")
        val token = value.asString
        receipts.reserve(identity, token, path)?.let { return it }
        return try {
            dispatch(data.toString().toByteArray()).also { receipts.settle(identity, token, it) }
        } catch (_: Exception) {
            receipts.unknown(identity, token)
            Reply.error(503,"ADMISSION_UNCONFIRMED","Admission could not be confirmed. Look up its receipt; do not submit again.")
        }
    }
    fun observed(identity: Identity, id: String) = receipts.observed(identity, id)
    private fun valid(value: String) = value.length == 36 && runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
    private fun denied() = Reply.error(403,"SCOPE_REQUIRED","The required inference or job-read permission is missing.")
}
