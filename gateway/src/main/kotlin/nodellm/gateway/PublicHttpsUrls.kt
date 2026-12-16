package nodellm.gateway

import java.net.URI
import java.net.URLEncoder

/**
 * URL rules for public HTTPS: the one gateway file that parses or encodes URLs with java.net on behalf of the tools.
 * Accepted URLs: https, a host, no credentials, port 443 or none, at most 2048 characters without spaces or backslashes.
 * Tools call the string-typed functions below and never see a java.net type.
 */
object PublicHttpsUrls {
    /** The parts java.net reports for a URL, as plain values. */
    class Parts(
        val scheme: String?,
        val host: String?,
        val port: Int,
        val rawPath: String?,
        val rawQuery: String?,
        val userInfo: String?,
        val rawUserInfo: String?,
    )

    /** The parts of [url] exactly as written, or null when the text is not a URI. */
    fun parts(url: String): Parts? = runCatching { URI(url) }.getOrNull()?.let { uri ->
        Parts(uri.scheme, uri.host, uri.port, uri.rawPath, uri.rawQuery, uri.userInfo, uri.rawUserInfo)
    }

    /** Throws IllegalArgumentException with the user-facing message when [url] is not an accepted public HTTPS URL. */
    fun requireValid(url: String) {
        parse(url)
    }

    fun isValid(url: String): Boolean = runCatching { parse(url) }.isSuccess

    /** Host of an accepted URL; IPv6 literals keep their brackets, as java.net reports them. */
    fun host(url: String): String = parse(url).host

    /** Form-encodes one query value (UTF-8), as the search providers expect. */
    fun encodeQuery(value: String): String = URLEncoder.encode(value, "UTF-8")

    internal fun parse(url: String): URI {
        require(url.length in 1..2048 && url.none { it <= ' ' || it == '\\' }) { "Use a public HTTPS URL" }
        val uri = URI(url)
        require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.port in setOf(-1, 443)) { "Only public HTTPS pages on port 443 are supported" }
        return uri
    }
}
