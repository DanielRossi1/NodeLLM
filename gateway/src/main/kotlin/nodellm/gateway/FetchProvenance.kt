package nodellm.gateway

import nodellm.core.ChatMessage
import java.net.URI

/**
 * Exfiltration guard for web.fetch. A URL is fetched without approval only when its normalized form was typed by the user
 * (before any attachment text was added) or returned by web.search. A URL the model built on its own, possibly carrying
 * chat data in its query, or a URL found inside an uploaded document, waits for the master's explicit approval.
 */
internal object FetchProvenance {
    /** Longest URL fetched without an explicit approval; longer URLs always wait for the master. */
    const val AUTO_FETCH_CHARACTERS = 512
    private const val SEARCH = "web.search"
    private val candidate = Regex("https?://[^\\s<>\"'`\\\\]+")
    private val trailingPunctuation = charArrayOf('.', ',', ';', ':', '!', '?', ')', ']')

    /**
     * Canonical form compared with the fetch: https only, lowercase host, default port and fragment dropped, path and query
     * kept exactly. Credentials are refused, so `https://data@trusted.host/` never matches `https://trusted.host/`.
     * The canonical string must pass [PublicHttps.validate], the same check the fetch applies, or the URL is not trusted.
     */
    fun normalize(url: String): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() != "https" || uri.rawUserInfo != null) return null
        val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        if (uri.port != -1 && uri.port != 443) return null
        val canonical = "https://$host" + uri.rawPath.orEmpty().ifEmpty { "/" } + uri.rawQuery?.let { "?$it" }.orEmpty()
        return canonical.takeIf { runCatching { PublicHttps.validate(it) }.isSuccess }
    }

    /** Normalized URLs written in [text], both as written and without sentence punctuation that may follow them. */
    fun urls(text: String): Set<String> = candidate.findAll(text).flatMap { match ->
        listOf(match.value, match.value.trimEnd(*trailingPunctuation)).mapNotNull(::normalize)
    }.toSet()

    /** URLs the user typed in [messages]; call it on the request before attachment expansion, never on expanded text. */
    fun typed(messages: List<ChatMessage>): Set<String> = messages.filter { it.role == "user" }.flatMapTo(mutableSetOf()) { urls(it.content) }

    /** Sources the model may fetch without approval: the user's typed URLs and what web.search returned in this conversation. */
    fun trusted(typed: Set<String>, transcript: List<ChatMessage>): Set<String> = transcript
        .filter { it.role == "tool" && it.name == SEARCH }
        .flatMapTo(typed.toMutableSet()) { urls(it.content) }

    /** True when [url] may be fetched without approval: short enough and already present in the conversation. */
    fun autoFetchable(url: String, trusted: Set<String>): Boolean =
        url.length <= AUTO_FETCH_CHARACTERS && normalize(url)?.let { it in trusted } == true
}
