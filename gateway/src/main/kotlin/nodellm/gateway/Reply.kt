package nodellm.gateway

import com.google.gson.GsonBuilder
import java.io.InputStream
import nodellm.core.SnapshotFields

/** [bytes], when set, is a binary body (audio) sent as is; its type is the `Content-Type` of [headers] and [body] is empty. */
data class Reply(val status: Int, val body: String, val stream: InputStream? = null, val headers: Map<String, String> = emptyMap(),
                 val bytes: ByteArray? = null) {
    override fun equals(other: Any?): Boolean = other is Reply && status == other.status && body == other.body && stream == other.stream &&
        headers == other.headers && bytes.contentEquals(other.bytes)
    override fun hashCode(): Int = listOf(status, body, stream, headers).hashCode() * 31 + (bytes?.contentHashCode() ?: 0)

    companion object {
        private val gson = GsonBuilder().serializeNulls().create()
        private const val SERIALIZATION_FAILED = "{\"code\":\"REPLY_SERIALIZATION_FAILED\",\"message\":\"The node could not format its answer. Try again.\"}"
        /** Every JSON reply passes through [SnapshotFields.finite], so NaN or Infinity never reach Gson and the reply stays valid. */
        fun json(status: Int, value: Any): Reply = try {
            Reply(status, gson.toJson(SnapshotFields.finite(value)))
        } catch (error: RuntimeException) {
            // A serialization fault is a server fault: it must never surface as a client-side validation error.
            System.err.println("NodeLLM reply serialization failed: ${error.javaClass.name}")
            Reply(500, SERIALIZATION_FAILED)
        }
        fun rateLimited(retryAfterSeconds: Int) = error(429, "RATE_LIMITED", "Too many requests for this key. Retry after $retryAfterSeconds s.")
            .copy(headers = mapOf("Retry-After" to retryAfterSeconds.toString()))
        /** [field], when set, names the request field at fault (top level and in `error`) so a form can highlight it. */
        fun error(status: Int, code: String, message: String, field: String? = null): Reply {
            val type = when (status) {
                401 -> "authentication_error"; 403 -> "permission_error"; 429 -> "rate_limit_error"
                in 500..599 -> "server_error"; else -> "invalid_request_error"
            }
            val fieldEntry: Map<String, String> = field?.let { mapOf("field" to it) } ?: emptyMap()
            return json(status, mapOf("code" to code, "message" to message,
                "error" to mapOf("code" to code, "message" to message, "type" to type) + fieldEntry) + fieldEntry)
        }
    }
}
