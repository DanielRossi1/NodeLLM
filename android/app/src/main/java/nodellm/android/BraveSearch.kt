package nodellm.android

import java.net.URLEncoder
import nodellm.gateway.*

class BraveSearch(private val secret: SearchSecret) {
    fun run(query: String, cancelled: () -> Boolean): ToolExecution {
        check(!cancelled()) { "Search cancelled" }
        val token = try { secret.read() } catch (_: Exception) { throw ToolUnavailable("Search key could not be read: configure it again on the phone.") }
            ?: throw ToolUnavailable("Configure the Brave Search key in server settings.")
        // Pinned public HTTPS: the validated address is the one connected to, with SNI and certificate verification, no redirects (the key never leaves this host).
        val url = "https://api.search.brave.com/res/v1/web/search?q=${URLEncoder.encode(query, "UTF-8")}&count=5"
        val deadline = System.nanoTime() + 10_000_000_000L
        try {
            val response = PublicHttps().get(url, { cancelled() || System.nanoTime() >= deadline }, follow = false, headers = mapOf("X-Subscription-Token" to token))
            check(response.status == 200) { when (response.status) {
                401, 403 -> "Brave Search key rejected: check the configuration on the phone."
                429 -> "Brave Search quota or rate limit reached. Try again later."
                else -> "Search provider unavailable (HTTP ${response.status})."
            } }
            check(response.body.size <= 524288) { "Search response exceeds 512 KiB" }
            return SearchResults.parse(response.body)
        } catch (error: IllegalStateException) { throw error }
        catch (_: Exception) { throw ToolUnavailable("Search connection failed. Check the network and configuration.") }
    }
}
