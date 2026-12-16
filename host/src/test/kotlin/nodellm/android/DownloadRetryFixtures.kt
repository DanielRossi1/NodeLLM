package nodellm.android

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection

/**
 * One scripted answer to a transfer request. Requests beyond the script are served completely.
 * [status] overrides the default 200/206; [failAt] stops the body after that many bytes, then [failure] is thrown (or the stream just ends).
 */
data class Step(val status: Int? = null, val failAt: Int? = null, val failure: IOException? = null, val ignoreRange: Boolean = false,
                val badRange: Boolean = false, val openFailure: IOException? = null)

/** Serves [data] over the scripted [steps]; records the Range start of every request in [offsets]. */
class ScriptedHub(private val data: ByteArray, private val steps: List<Step>) : HubHttp() {
    val offsets = mutableListOf<Long?>()
    override fun open(address: String, range: Long?, end: Long?): HttpsURLConnection {
        val step = synchronized(offsets) { offsets.add(range); steps.getOrNull(offsets.size - 1) ?: Step() }
        step.openFailure?.let { throw it }
        val from = range?.toInt() ?: 0
        val status = step.status ?: if (from > 0 && !step.ignoreRange) 206 else 200
        if (status !in setOf(200, 206)) return ScriptedConnection(status, null, ByteArrayInputStream(ByteArray(0)))
        val start = if (status == 206) from else 0
        val header = when { status == 206 && step.badRange -> "bytes 0-1/2"; status == 206 -> "bytes $start-${data.size - 1}/${data.size}"; else -> null }
        val body = data.copyOfRange(start, data.size)
        return ScriptedConnection(status, header, ScriptedBody(body, minOf(body.size, step.failAt ?: body.size), step.failure))
    }
}

private class ScriptedBody(private val bytes: ByteArray, private val stopAt: Int, private val failure: IOException?) : InputStream() {
    private var position = 0
    override fun read(): Int = error("single-byte reads are not used by the transfer")
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (position >= stopAt) { failure?.let { throw it }; return -1 }
        val count = minOf(length, stopAt - position)
        System.arraycopy(bytes, position, buffer, offset, count); position += count
        return count
    }
}

private class ScriptedConnection(private val status: Int, private val contentRange: String?, private val body: InputStream) :
    HttpsURLConnection(URI("https://huggingface.co/fixture").toURL()) {
    override fun connect() = Unit
    override fun disconnect() = Unit
    override fun usingProxy() = false
    override fun getCipherSuite() = "fixture"
    override fun getLocalCertificates(): Array<java.security.cert.Certificate>? = null
    override fun getServerCertificates(): Array<java.security.cert.Certificate> = emptyArray()
    override fun getResponseCode() = status
    override fun getHeaderField(name: String) = if (name == "Content-Range") contentRange else null
    override fun getInputStream(): InputStream = body
}
