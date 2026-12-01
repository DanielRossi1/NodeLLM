package nodellm.gateway

import nodellm.core.*
import java.io.File
import java.util.Base64

/** Regression: a base64 chunk of 48 KiB plus its JSON wrapper exceeded the 64 KiB body limit and failed with 400. */
fun main() {
    val root = File(System.getProperty("java.io.tmpdir"), "attachment-chunk-body-checks").apply { deleteRecursively(); mkdirs() }
    val master = Identity("chunk-master", "native", Role.MASTER, emptySet())
    val keys = KeyRegistry()
    val anna = keys.issue(master, Channel.NATIVE, "anna", Scopes.user).secret
    val service = Attachments(AttachmentStore(root.resolve("store"), AttachmentLimits(fileBytes = 1 shl 20, userBytes = 1 shl 22, chunkBytes = 1 shl 20)), executor = { it.run() })
    JobEngine(PriorityScheduler(QueuePolicy()), null).use { engine ->
        val gateway = Gateway(keys, engine, attachments = service, limiter = RequestRateLimiter.unlimited())
        fun call(method: String, path: String, body: ByteArray, type: String = "application/json") =
            gateway.dispatch(method, path, "Bearer $anna", type, body)
        val size = 48 * 1024 + 1
        val bytes = ByteArray(size) { (it % 251).toByte() }
        val id = call("POST", "/api/attachments", """{"name":"grande.txt","bytes":$size}""".toByteArray()).body
            .let { Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").find(it)!!.groupValues[1] }
        val chunk = bytes.copyOf(48 * 1024)
        val wrapper = """{"base64":"${Base64.getEncoder().encodeToString(chunk)}"}""".toByteArray()
        check(wrapper.size > 65_536) { "The regression needs a body above the old 64 KiB limit" }
        val accepted = call("PUT", "/api/attachments/$id/content/0", wrapper)
        check(accepted.status == 200) { "48 KiB base64 chunk rejected: ${accepted.status} ${accepted.body}" }
        val rest = Base64.getEncoder().encodeToString(bytes.copyOfRange(48 * 1024, size))
        check(call("PUT", "/api/attachments/$id/content/${48 * 1024}", """{"base64":"$rest"}""".toByteArray()).status == 200)
        val oversized = """{"base64":"${"A".repeat(87_401)}"}""".toByteArray()
        check(call("PUT", "/api/attachments/$id/content/0", oversized).status == 400) { "Character cap still enforced" }
        val tooLargeBody = """{"base64":"${"A".repeat(140_000)}"}""".toByteArray()
        check(call("PUT", "/api/attachments/$id/content/0", tooLargeBody).status == 400) { "Body above 128 KiB is not a chunk" }
    }
    println("Attachment chunk body checks passed: 48 KiB base64 chunk accepted in a 128 KiB chunk body, character cap kept")
}
