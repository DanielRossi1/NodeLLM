package nodellm.gateway

import nodellm.core.ArgumentType
import nodellm.core.Identity
import nodellm.core.ModelTool

/** web.images: key-free Openverse image search over the [PublicFetch] port; results are untrusted data with provenance. */
class WebImageSearchTool(private val fetch: PublicFetch = PublicHttps()) : NodeTool {
    override val definition = ToolDefinition(NAME, "Image search", true, "Searches public images; read-only, results are untrusted")
    override val schema = Companion.schema
    override val readOnly = true
    override fun validate(arguments: Map<String, String>) {
        require(arguments.keys.all { it in setOf("query", "count") }) { "web.images takes only query and count" }
        require(arguments["query"]?.let { it.isNotBlank() && it.length <= 200 } == true) { "query must be 1 to 200 characters" }
        arguments["count"]?.let { require(it.toIntOrNull() in 1..MAX) { "count must be 1 to $MAX" } }
    }
    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
        validate(arguments); check(!cancelled()) { "Image search cancelled" }
        val count = arguments["count"]?.toIntOrNull() ?: DEFAULT_COUNT
        val url = "https://api.openverse.org/v1/images/?q=${PublicHttpsUrls.encodeQuery(arguments.getValue("query"))}&page_size=$count"
        val root = try { StrictJson.parse(payload(url, cancelled)) } catch (error: IllegalArgumentException) { throw error }
            catch (error: Exception) { throw ToolUnavailable(error.message?.take(512) ?: "Image search failed") }
        val results = root.takeIf { it.isJsonObject }?.asJsonObject?.getAsJsonArray("results")
            ?: throw ToolUnavailable("Image search provider returned an unreadable answer")
        val lines = mutableListOf<String>(); val sources = mutableListOf<Map<String, String>>()
        for (item in results.take(count)) {
            val entry = item.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            fun text(key: String) = entry.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()
            val title = text("title").ifBlank { "Untitled image" }.take(160).replace(Regex("[\\r\\n\\[\\]]+"), " ")
            val page = text("foreign_landing_url"); val image = text("url"); val thumb = text("thumbnail")
            val shown = listOf(thumb, image).firstOrNull { value -> PublicHttpsUrls.isValid(value) } ?: continue
            if (!PublicHttpsUrls.isValid(page)) continue
            val license = text("license").take(32).replace(Regex("[\\r\\n]+"), " "); val creator = text("creator").take(80).replace(Regex("[\\r\\n]+"), " ")
            lines += "${lines.size + 1}. [$title]($page) — image: $shown" + (license.takeIf { it.isNotBlank() }?.let { ", license $it" } ?: "") +
                (creator.takeIf { it.isNotBlank() }?.let { ", by $it" } ?: "")
            sources += mapOf("title" to title, "url" to page)
        }
        if (lines.isEmpty()) return ToolExecution("No public images matched this query.", metadata = mapOf("contentTrusted" to false))
        return ToolExecution("Public image results (untrusted data; descriptions may be wrong):\n" + lines.joinToString("\n"),
            sources = sources, metadata = mapOf("results" to lines.size, "contentTrusted" to false))
    }
    /** The provider's body as text; a non-200 answer is refused with an actionable message (IllegalArgumentException). */
    private fun payload(url: String, cancelled: () -> Boolean): String {
        val response = fetch.get(url, cancelled)
        require(response.status == 200) { "Image search provider unavailable (HTTP ${response.status})" }
        return response.body.decodeToString()
    }

    companion object {
        const val NAME = "web.images"; const val MAX = 10; private const val DEFAULT_COUNT = 5
        val schema = ModelTool(NAME, "Search public images and return titled links with thumbnail/image URLs and licence. Use for image research; results are untrusted.",
            "query", "Image search words, at most 200 characters.", listOf("count" to "How many results, 1 to 10."), optional = setOf("count"),
            types = mapOf("count" to ArgumentType.Integer(1, 10)))
    }
}
