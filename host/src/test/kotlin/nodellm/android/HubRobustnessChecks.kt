package nodellm.android

import java.io.File
import java.net.URI
import javax.net.ssl.HttpsURLConnection

private class StatusConnection(private val status: Int, private val data: ByteArray = ByteArray(0), private val range: String? = null) :
    HttpsURLConnection(URI("https://huggingface.co/fixture").toURL()) {
    override fun connect() = Unit
    override fun disconnect() = Unit
    override fun usingProxy() = false
    override fun getCipherSuite() = "fixture"
    override fun getLocalCertificates(): Array<java.security.cert.Certificate>? = null
    override fun getServerCertificates(): Array<java.security.cert.Certificate> = emptyArray()
    override fun getResponseCode() = status
    override fun getHeaderField(name: String) = if (name == "Content-Range") range else null
    override fun getInputStream() = java.io.ByteArrayInputStream(data)
}

private const val HASH = "0123456789abcdef0123456789abcdef01234567"

/** Regressions: one malformed tree entry hid every variant of a repository; an HTTP 416 on resume failed the download for good. */
fun main() {
    // E. Entries without a size, a path or an object shape are skipped; the valid variants stay listed.
    val http = object : HubHttp() {
        override fun json(path: String): ByteArray = when {
            path.endsWith("/tree/$HASH?recursive=true") -> """[
                {"type":"file","path":"no-size-Q4.gguf","lfs":{"oid":"${"a".repeat(64)}"}},
                {"type":"file","size":10,"lfs":{"oid":"${"a".repeat(64)}"}},
                {"type":"file","path":"bad-size.gguf","size":"big"},
                {"type":"file","path":"bad-lfs.gguf","size":5,"lfs":"x"},
                7, null, {"type":5,"path":"x.gguf","size":1},
                {"type":"file","path":"good-Q4.gguf","size":1000,"lfs":{"oid":"${"b".repeat(64)}"}},
                {"type":"file","path":"nolfs-Q8.gguf","size":2000}
            ]"""
            else -> """{"sha":"$HASH"}"""
        }.toByteArray()
    }
    @Suppress("UNCHECKED_CAST") val files = HubCatalog(http).variants("fixture/model")["files"] as List<Map<String, Any?>>
    val byPath = files.associateBy { it["path"] }
    check(byPath.keys == setOf("bad-lfs.gguf", "good-Q4.gguf", "nolfs-Q8.gguf")) { "malformed entries are skipped: ${byPath.keys}" }
    check(byPath["good-Q4.gguf"]?.get("supported") == true && byPath["nolfs-Q8.gguf"]?.get("supported") == false && byPath["bad-lfs.gguf"]?.get("supported") == false)

    // E2. Malformed search results (null, non-object, null or textual counts) are skipped or zeroed; the search still answers.
    val searching = object : HubHttp() {
        override fun json(path: String): ByteArray = when {
            path.startsWith("/api/models?search=") -> """[null, 7, "x", {"id":5}, {"id":"org/good-GGUF","downloads":null,"likes":"many"}, {"id":"org/other-GGUF","downloads":12,"likes":3}]"""
            else -> """{"sha":"$HASH"}"""
        }.toByteArray()
    }
    @Suppress("UNCHECKED_CAST") val found = (HubCatalog(searching).search("gguf")["repositories"] as List<Map<String, Any>>).associateBy { it["id"] }
    check(found.keys == setOf("org/good-GGUF", "org/other-GGUF") && found["org/good-GGUF"]?.get("downloads") == 0L && found["org/other-GGUF"]?.get("downloads") == 12L) { "$found" }

    // F. A 416 at the resume offset empties the partial file and restarts from 0.
    val root = File("build/download-416").apply { deleteRecursively(); mkdirs() }
    val data = ByteArray(5000) { (it % 251).toByte() }
    val variant = HubVariant("fixture/model", HASH, "m.gguf", data.size.toLong(), "c".repeat(64), null)
    val ranges = mutableListOf<Long?>()
    val server = object : HubHttp() {
        override fun open(address: String, range: Long?, end: Long?): HttpsURLConnection {
            ranges += range
            return if (range != null) { StatusConnection(416) } else StatusConnection(200, data)
        }
    }
    val transfer = DownloadTransfer(server, DownloadRetry(baseDelayMillis = 0, maxDelayMillis = 0), { true }, { false }, { _, _, _ -> })
    val partial = File(root, "m.partial").apply { writeBytes(ByteArray(3000) { 9 }) }
    transfer.fetch(variant, partial)
    check(ranges == listOf(3000L, 3000L, null) && partial.readBytes().contentEquals(data)) { "no size: retried once, then restarted from 0: $ranges" }

    // F2. A 416 reporting a size different from the partial file restarts at once; one reporting the partial's own size means it is complete.
    fun transferWith(reply: (Long?) -> HttpsURLConnection, log: MutableList<Long?>) = DownloadTransfer(object : HubHttp() {
        override fun open(address: String, range: Long?, end: Long?): HttpsURLConnection { log += range; return reply(range) }
    }, DownloadRetry(baseDelayMillis = 0, maxDelayMillis = 0), { true }, { false }, { _, _, _ -> })
    val shrunk = mutableListOf<Long?>()
    val stale = File(root, "stale.partial").apply { writeBytes(ByteArray(3000) { 9 }) }
    transferWith({ range -> if (range != null) StatusConnection(416, range = "bytes */2000") else StatusConnection(200, data) }, shrunk).fetch(variant, stale)
    check(shrunk == listOf(3000L, null) && stale.readBytes().contentEquals(data)) { "remote smaller: truncated and restarted immediately: $shrunk" }
    val complete = mutableListOf<Long?>()
    val whole = File(root, "whole.partial").apply { writeBytes(data.copyOf(3000)) }
    transferWith({ range -> if (range != null) StatusConnection(416, range = "bytes */3000") else StatusConnection(200, data) }, complete).fetch(variant, whole)
    check(complete == listOf(3000L) && whole.length() == 3000L) { "remote equals partial: kept for verification, nothing re-fetched: $complete" }
    val flaky = mutableListOf<Long?>()
    val recovering = File(root, "flaky.partial").apply { writeBytes(data.copyOf(3000)) }
    var asked = 0
    transferWith({ range -> when { range == null -> StatusConnection(200, data); asked++ == 0 -> StatusConnection(416); else -> StatusConnection(206, data.copyOfRange(3000, 5000), "bytes 3000-4999/5000") } }, flaky).fetch(variant, recovering)
    check(flaky == listOf(3000L, 3000L) && recovering.readBytes().contentEquals(data)) { "a transient 416 without size is retried and the partial kept: $flaky" }
    println("Hub robustness checks passed: malformed tree entries skipped, 416 restarts the partial from 0")
}
