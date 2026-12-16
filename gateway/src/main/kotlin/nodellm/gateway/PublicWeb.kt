package nodellm.gateway

/**
 * web.search (key-free provider path) and web.fetch page reads, both over the [PublicFetch] port.
 * The app layer adds configured providers and maps failures to user-facing errors; host checks run this with a fake.
 */
class PublicWeb(private val fetch: PublicFetch = PublicHttps()) {
    fun searchLite(query: String, cancelled: () -> Boolean): ToolExecution {
        val response = fetch.get("https://lite.duckduckgo.com/lite/?q=${PublicHttpsUrls.encodeQuery(query)}", cancelled)
        check(response.status == 200) { "Search provider unavailable (HTTP ${response.status}). Try again later." }
        return WebText.search(response.body.toString(Charsets.UTF_8))
    }

    fun read(url: String, offset: Int, cancelled: () -> Boolean): ToolExecution = WebText.page(fetch.get(url, cancelled), offset)
}
