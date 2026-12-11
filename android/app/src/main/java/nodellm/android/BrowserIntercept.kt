package nodellm.android

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import nodellm.gateway.BrowserEgress
import nodellm.gateway.HtmlPreamble

/**
 * Serves every request of a browsed page through [BrowserFetcher]; nothing reaches the network any other way.
 * Refused: methods other than GET (the interceptor cannot see a body, so a POST cannot be policed), non-https schemes,
 * anything [BrowserEgress] denies, and requests beyond the per-session budgets. A main-frame redirect is not followed here:
 * [redirect] receives the target so the WebView navigates to it and the hop is checked like any other address.
 */
class BrowserIntercept(private val fetcher: BrowserFetcher, private val cancelled: () -> Boolean, private val redirect: (String) -> Unit) {
    @Volatile var mainError: String? = null
    private var requests = 0; private var bytes = 0L; private var hops = 0
    private val passed = setOf("content-type", "content-language", "content-security-policy", "access-control-allow-origin", "access-control-allow-credentials", "cache-control", "last-modified")

    fun reset() { requests = 0; bytes = 0; hops = 0; mainError = null }

    fun serve(request: WebResourceRequest): WebResourceResponse {
        val url = request.url.toString(); val main = request.isForMainFrame
        if (main) mainError = null
        fun refuse(status: Int, why: String): WebResourceResponse {
            if (main) mainError = why
            return WebResourceResponse("text/plain", "utf-8", status, "Blocked", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(why.toByteArray()))
        }
        if (request.method != "GET") return refuse(405, "Blocked: only GET requests are allowed in the browser.")
        if (!url.startsWith("https://")) return refuse(403, "Blocked: only https pages are allowed.")
        synchronized(this) { if (++requests > MAX_REQUESTS) return refuse(429, "Blocked: this browser session made too many requests.") }
        try {
            BrowserEgress.check(url)
            val response = fetcher.get(url, !main, cancelled)
            if (main && response.status in 301..308 && response.status != 304 && response.status != 305 && response.status != 306) {
                check(++hops <= 5) { "Too many redirects" }
                val target = java.net.URI(url).resolve(response.headers["location"] ?: error("Redirect has no destination")).toString()
                BrowserEgress.check(target); redirect(target)
                return WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }
            synchronized(this) { bytes += response.body.size; if (bytes > MAX_BYTES) return refuse(413, "Blocked: this browser session downloaded too much.") }
            if (response.status in 300..399) return refuse(502, "Blocked: unexpected redirect.")
            val type = response.headers["content-type"].orEmpty()
            val mainType = type.substringBefore(';').trim().lowercase()
            val documentLike = main || request.requestHeaders.entries.any { it.key.equals("Accept", true) && it.value.contains("text/html") }
            if (documentLike && mainType != "text/html") return refuse(403, "Blocked: only HTML pages are allowed in the browser.")
            val html = mainType.equals("text/html")
            // HTML gets the hardening script first, in every frame; the page's CSP would block that inline script, so it is not passed on.
            val headers = response.headers.filterKeys { it in passed && !(html && it == "content-security-policy") }
            val body = if (html) HtmlPreamble.inject(response.body, BrowserPageScript.HARDEN) else response.body
            return WebResourceResponse(type.substringBefore(';').trim().ifEmpty { "application/octet-stream" },
                type.substringAfter("charset=", "").substringBefore(';').trim().trim('"').ifEmpty { null }, response.status.coerceIn(200, 599), "OK", headers, ByteArrayInputStream(body))
        } catch (error: Exception) {
            return refuse(502, "Blocked or unavailable: ${error.message?.take(200) ?: "request failed"}")
        }
    }
    private companion object { const val MAX_REQUESTS = 120; const val MAX_BYTES = 8L shl 20 }
}
