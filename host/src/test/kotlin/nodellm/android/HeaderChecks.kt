package nodellm.android

import java.io.ByteArrayOutputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Remote GGUF headers are read in one forward pass of 1 MiB Ranges, bounded by a 30 s budget; a large vocabulary (Qwen3.5)
 *  needs about 11 blocks and must not be re-read from byte zero. Listings of a pinned revision are fetched once. */
fun headerChecks() {
    fun number(out: ByteArrayOutputStream, value: Long, bytes: Int) { repeat(bytes) { out.write((value shr (it * 8)).toInt() and 255) } }
    fun string(out: ByteArrayOutputStream, value: String) { number(out, value.length.toLong(), 8); out.write(value.toByteArray()) }
    fun small(): ByteArray {
        val data = ByteArrayOutputStream()
        number(data, 0x46554747, 4); number(data, 3, 4); number(data, 0, 8); number(data, 3, 8)
        repeat(3) { string(data, "fixture.padding$it"); number(data, 8, 4); string(data, "x".repeat(450_000)) }   // skipped values are never downloaded
        return data.toByteArray().copyOf(2_000_000)
    }
    fun largeVocabulary(): ByteArray {   // about 11 MiB of tokenizer strings before the (empty) tensor table
        val data = ByteArrayOutputStream()
        number(data, 0x46554747, 4); number(data, 3, 4); number(data, 0, 8); number(data, 1, 8)
        string(data, "tokenizer.ggml.tokens"); number(data, 9, 4); number(data, 8, 4); number(data, 250_000, 8)
        repeat(250_000) { string(data, "token-%032d".format(it)) }
        return data.toByteArray()
    }
    class Server(val bytes: ByteArray, var invalid: Boolean = false, var truncated: Boolean = false, var full: Boolean = false, var beforeSecond: () -> Unit = {}) {
        val ranges = mutableListOf<Pair<Long, Long>>(); var disconnected = 0; var opens = 0
        val http = object : HubHttp() {
            override fun open(address: String, range: Long?, end: Long?): HttpsURLConnection {
                val start = range!!; val last = end!!; ranges.add(start to last)
                if (++opens == 2) beforeSecond()
                return object : HttpsURLConnection(URL("https://huggingface.co/fixture")) {
                    override fun connect() = Unit
                    override fun disconnect() { disconnected++ }
                    override fun usingProxy() = false
                    override fun getCipherSuite() = "fixture"
                    override fun getLocalCertificates(): Array<java.security.cert.Certificate>? = null
                    override fun getServerCertificates(): Array<java.security.cert.Certificate> = emptyArray()
                    override fun getResponseCode() = if (full) 200 else 206
                    override fun getHeaderField(name: String) = if (name == "Content-Range") "bytes ${if (invalid) start + 1 else start}-${minOf(last, bytes.size - 1L)}/${bytes.size}" else null
                    override fun getInputStream(): java.io.InputStream = (if (full) bytes.copyOf((last + 1).toInt())
                        else bytes.copyOfRange(start.toInt(), minOf(last + 1, bytes.size.toLong()).toInt()).let { if (truncated) it.copyOf(it.size - 16) else it }).inputStream()
                }
            }
        }
    }
    val bytes = small()
    val variant = HubVariant("fixture/model","a".repeat(40),"fixture.gguf",bytes.size.toLong(),"0".repeat(64),null)
    var now = 0L
    val first = Server(bytes)
    val descriptor = HubModelHeader(first.http) { now }.inspect(variant)
    check(descriptor.bytes == bytes.size.toLong() && descriptor.metadataSource.contains("not yet verified"))
    check(first.ranges == listOf(0L to 1_048_575L)) { "only the block the parser reaches is requested: ${first.ranges}" }
    check(first.disconnected == 1) { "every block connection is closed: ${first.disconnected}" }

    val large = largeVocabulary(); val largeVariant = HubVariant("fixture/model","a".repeat(40),"large.gguf",large.size.toLong(),"0".repeat(64),null)
    val big = Server(large)
    val blocks = (large.size + HubModelHeader.BLOCK - 1) / HubModelHeader.BLOCK
    HubModelHeader(big.http) { now }.inspect(largeVariant)
    check(big.ranges.size.toLong() == blocks) { "each block is read once, not re-read per size step: ${big.ranges.size} of $blocks" }
    check(big.ranges.zipWithNext().all { (a, b) -> b.first == a.second + 1 }) { "blocks are contiguous: ${big.ranges.take(3)}" }

    check(HubModelHeader(Server(bytes, full = true).http) { now }.inspect(variant).bytes == bytes.size.toLong()) { "a 200 reply to the first block restarts at byte zero" }
    val midHeader = runCatching { HubModelHeader(Server(large, full = true).http) { now }.inspect(largeVariant) }.exceptionOrNull()
    check(midHeader?.message?.contains("ignored the header range") == true) { "a 200 reply to a later block is refused: ${midHeader?.message}" }
    check(runCatching { HubModelHeader(Server(bytes, invalid = true).http) { now }.inspect(variant) }.isFailure) { "a wrong Content-Range is refused" }
    check(runCatching { HubModelHeader(Server(bytes, truncated = true).http) { now }.inspect(variant) }.isFailure) { "a truncated block is refused" }

    var clock = 0L
    val slow = Server(large, beforeSecond = { clock += 31_000_000_000L })
    val timeout = runCatching { HubModelHeader(slow.http) { clock }.inspect(largeVariant) }.exceptionOrNull()
    check(timeout?.message == HubModelHeader.TIMEOUT_MESSAGE && timeout.message!!.contains("Retry")) { "a stalled header reports the timeout: ${timeout?.message}" }
    check(slow.ranges.size == 2) { "the budget ends while the second block is read; no third block is requested: ${slow.ranges.size}" }
    println("Remote header checks passed: 1 MiB forward blocks, large vocabulary read once in blocks, 200 mid-header refused, malformed and truncated blocks refused, 30 s budget reported with Retry")
}
