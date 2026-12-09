package nodellm.gateway

import java.net.URI
private val TAG = Regex("<[^>]*>")

object SearchResults {
    fun parse(body: ByteArray): ToolExecution {
        val response = JsonInput.objectFrom(body, 524288)
        val results = response.getAsJsonObject("web")?.getAsJsonArray("results") ?: return ToolExecution("No results available.")
        val sources = results.take(5).mapNotNull { entry ->
            val item = entry.asJsonObject
            val url = item.get("url")?.asString ?: return@mapNotNull null
            val uri = runCatching { URI(url) }.getOrNull() ?: return@mapNotNull null
            if (uri.scheme !in setOf("https", "http") || uri.host == null || uri.userInfo != null || url.length > 2048) return@mapNotNull null
            fun text(name: String, limit: Int) = (item.get(name)?.asString ?: "").replace(TAG, "").take(limit)
            mapOf("title" to text("title", 240), "url" to url, "snippet" to text("description", 1200))
        }
        val output = sources.mapIndexed { index, source -> "[${index + 1}] ${source["title"]}\n${source["url"]}\n${source["snippet"]}" }.joinToString("\n\n")
        return ToolExecution(output.ifBlank { "No results available." }, sources = sources,
            metadata = mapOf("provider" to "Brave Search", "resultLimit" to 5, "contentTrusted" to false))
    }
}
