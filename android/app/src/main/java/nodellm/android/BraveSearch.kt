package nodellm.android

import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection
import java.io.ByteArrayOutputStream
import nodellm.gateway.*

class BraveSearch(private val secret: SearchSecret) {
    fun run(query: String, cancelled: () -> Boolean): ToolExecution {
        check(!cancelled()) { "Ricerca annullata" }
        val token = try { secret.read() } catch (_: Exception) { throw ToolUnavailable("Search key could not be read: configure it again on the phone.") }
            ?: throw ToolUnavailable("Configure the Brave Search key in server settings.")
        val host = "api.search.brave.com"
        check(InetAddress.getAllByName(host).all { !it.isAnyLocalAddress && !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isSiteLocalAddress && !it.isMulticastAddress }) { "Search provider cannot be reached securely" }
        val connection = URL("https://$host/res/v1/web/search?q=${URLEncoder.encode(query, "UTF-8")}&count=5").openConnection() as HttpsURLConnection
        connection.connectTimeout = 4000; connection.readTimeout = 5000; connection.instanceFollowRedirects = false
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("X-Subscription-Token", token)
        try {
            val status = connection.responseCode
            check(status == 200) { when (status) {
                401, 403 -> "Brave Search key rejected: check the configuration on the phone."
                429 -> "Brave Search quota or rate limit reached. Try again later."
                else -> "Search provider unavailable (HTTP $status)."
            } }
            val output = ByteArrayOutputStream()
            val deadline = System.nanoTime() + 10_000_000_000L
            connection.inputStream.use { input ->
                val buffer = ByteArray(4096)
                while (true) {
                    check(!cancelled() && System.nanoTime() < deadline) { "Ricerca annullata o scaduta" }
                    val size = input.read(buffer); if (size < 0) break
                    check(output.size() + size <= 524288) { "Search response exceeds 512 KiB" }; output.write(buffer, 0, size)
                }
            }
            return SearchResults.parse(output.toByteArray())
        } catch (error: IllegalStateException) { throw error }
        catch (_: Exception) { throw ToolUnavailable("Search connection failed. Check the network and configuration.") }
        finally { connection.disconnect() }
    }
}
