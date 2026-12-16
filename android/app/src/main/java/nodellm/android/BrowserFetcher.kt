package nodellm.android

import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import nodellm.gateway.PublicFetchResponse
import nodellm.gateway.PublicHttps

/** The only way a browsed page reaches the network: the node's controlled fetch path. */
interface BrowserFetcher {
    fun get(url: String, follow: Boolean, cancelled: () -> Boolean): PublicFetchResponse
}

/** Production path: pinned public DNS answer, TLS verified, no credentials or cookies on the wire, 4 MiB cap. */
class PublicBrowserFetcher : BrowserFetcher {
    private val public = PublicHttps()
    override fun get(url: String, follow: Boolean, cancelled: () -> Boolean) = public.get(url, cancelled, follow)
}

/**
 * Test seam, built only for debuggable apps: the reserved host [HOST] is served from a plain-HTTP fixture on 127.0.0.1:[port]
 * (the instrumentation test's own server). Everything else, including every private address, still takes [next].
 */
class FixtureFetcher(private val port: Int, private val next: BrowserFetcher) : BrowserFetcher {
    override fun get(url: String, follow: Boolean, cancelled: () -> Boolean): PublicFetchResponse {
        val uri = URI(url)
        if (uri.host != HOST) return next.get(url, follow, cancelled)
        val connection = URL("http://127.0.0.1:$port${uri.rawPath.orEmpty().ifEmpty { "/" }}${uri.rawQuery?.let { "?$it" }.orEmpty()}").openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false; connection.connectTimeout = 3000; connection.readTimeout = 5000
        try {
            val headers = connection.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }.mapValues { it.value.last() }
            val body = (if (connection.responseCode >= 400) connection.errorStream else connection.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
            return PublicFetchResponse(url, connection.responseCode, headers, body)
        } finally { connection.disconnect() }
    }
    companion object { const val HOST = "fixture.test" }
}
