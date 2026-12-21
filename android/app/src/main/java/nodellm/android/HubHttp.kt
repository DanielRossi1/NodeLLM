package nodellm.android

import nodellm.gateway.PublicAddress
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/** Official Hub/CDN only; redirects never carry the Hub bearer to a CDN. */
open class HubHttp(private val credential: () -> String? = { null }) {
    open fun open(address: String, range: Long? = null, end: Long? = null): HttpsURLConnection {
        var current: URL = URI(address).toURL()
        repeat(6) {
            validate(current)
            val connection = current.openConnection() as HttpsURLConnection
            connection.instanceFollowRedirects = false; connection.connectTimeout = 10_000; connection.readTimeout = 20_000
            connection.setRequestProperty("User-Agent", "NodeLLM/0.1")
            connection.setRequestProperty("Accept-Encoding", "identity")
            range?.let { connection.setRequestProperty("Range", "bytes=$it-${end ?: ""}") }
            if (current.host == "huggingface.co") credential()?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            val status = connection.responseCode
            if (status !in setOf(301, 302, 303, 307, 308)) return connection
            val target = connection.getHeaderField("Location") ?: run { connection.disconnect(); error("Provider redirect has no destination") }
            val next = current.toURI().resolve(target).toURL(); connection.disconnect(); current = next
        }
        throw IllegalStateException("Too many Hugging Face provider redirects")
    }
    open fun json(path: String): ByteArray {
        val connection = open("https://huggingface.co$path")
        try {
            check(connection.responseCode == 200) { diagnostic(connection.responseCode) }
            val output = java.io.ByteArrayOutputStream(); val deadline = System.nanoTime() + 10_000_000_000L
            connection.inputStream.use { input ->
                val buffer = ByteArray(32768)
                while (true) {
                    check(System.nanoTime() < deadline) { "The Hugging Face catalog did not respond in time" }
                    val count = input.read(buffer); if (count < 0) break
                    check(output.size() + count <= 8 * 1024 * 1024) { "Catalog response is too large" }
                    output.write(buffer, 0, count)
                }
            }
            return output.toByteArray()
        } finally { connection.disconnect() }
    }
    companion object {
        fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        fun validate(url: URL) {
            if (url.protocol != "https" || url.userInfo != null || url.port !in setOf(-1, 443)) throw IllegalStateException("Hugging Face download refused: only plain HTTPS on port 443 is allowed")
            if (!(url.host == "huggingface.co" || url.host == "hf.co" || url.host.endsWith(".hf.co"))) throw IllegalStateException("Hugging Face download refused: ${url.host} is not an official Hub or CDN host")
            // Accepted risk, documented: HttpsURLConnection resolves the name again when it connects, so the address checked here is not
            // pinned (DNS rebinding between the check and the connect). Connecting to the checked address would need a custom socket factory
            // that also keeps SNI and certificate matching for the host; HttpURLConnection offers no such hook. The residual risk is low: the
            // handshake verifies the server certificate against the official host name, so a local address cannot answer as huggingface.co
            // or an hf.co CDN name without a certificate that a trusted authority issued for it, and only HTTPS on port 443 is ever used.
            // Resolution fails with UnknownHostException while offline (retried as a network error); a local answer is a network state too, so it is retried, never used.
            val addresses = java.net.InetAddress.getAllByName(url.host)
            if (addresses.isEmpty() || addresses.any(::isLocalAddress))
                throw java.io.IOException("The network resolved ${url.host} to a local address: check the connection")
        }
        /** The same ranges as web fetches: a Hub or CDN name that resolves into any of them is refused. */
        internal fun isLocalAddress(address: java.net.InetAddress) = !PublicAddress.isPublic(address)
        fun diagnostic(status: Int) = when (status) {
            401, 403 -> "The repository requires a token or authorized access on Hugging Face"
            404 -> "Repository or variant unavailable"
            429 -> "Hugging Face rate limit reached: try again later"
            else -> "Hugging Face answered HTTP $status"
        }
    }
}
