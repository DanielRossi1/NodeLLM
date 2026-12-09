package nodellm.gateway
private val BLOCK_BREAK = Regex("(?i)</(?:p|div|h[1-6]|li|tr|section|article|br)\\s*>|<br\\s*/?>")
private val SPACE_RUN = Regex("[\\t \\r]+")
private val LINE_PADDING = Regex(" *\n *")
private val BLANK_RUN = Regex("\n{3,}")
private val ENTITY = Regex("&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|amp|quot|apos|lt|gt|nbsp);")


/** Extracts inert text, never executes page markup. Results remain untrusted input to the model. */
object WebText {
    private val RESULT_LINK=Regex("(?i)class=['\"][^'\"]*result-link[^'\"]*['\"]")
    private val SNIPPET=Regex("(?i)class=['\"]result-snippet['\"]")
    private val HREF=Regex("href=['\"]([^'\"]+)['\"]")
    /** Linear in the page size: unclosed tags cannot trigger backtracking (see [HtmlScan]). */
    fun text(html: String): String {
        val main=HtmlScan.mainContent(html)
        val lines=HtmlScan.removeDropped(main).replace(BLOCK_BREAK,"\n")
        return entities(HtmlScan.removeTags(lines)).replace(SPACE_RUN," ").replace(LINE_PADDING,"\n").replace(BLANK_RUN,"\n\n").trim()
    }
    fun entities(value: String): String = value.replace(ENTITY) { match ->
        val entity=match.groupValues[1]
        val code=when { entity.startsWith("#x")->entity.drop(2).toIntOrNull(16);entity.startsWith('#')->entity.drop(1).toIntOrNull();else->mapOf("amp" to 38,"quot" to 34,"apos" to 39,"lt" to 60,"gt" to 62,"nbsp" to 32)[entity] }
        code?.takeIf { it in 1..0x10ffff && it !in 0xd800..0xdfff }?.let { String(Character.toChars(it)) } ?: " "
    }
    /** A read failure names its site: two different pages failing alike are not an "identical result without progress". */
    fun failure(url: String,message: String?): String {
        val text=message?.take(500) ?: "Could not read the public HTTPS page."
        val host=runCatching { java.net.URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() && it.length<=253 } ?: return text
        return "$host: $text"
    }
    fun page(response: PublicHttps.Response,offset: Int=0): ToolExecution {
        check(response.status==200) { "Page unavailable (HTTP ${response.status})" }
        val type=response.headers["content-type"].orEmpty().substringBefore(';').lowercase()
        require(type.startsWith("text/") || type in setOf("application/xhtml+xml","application/json")) { "This URL is not a readable text page" }
        val raw=response.body.toString(Charsets.UTF_8);val readable=if(type.contains("html"))text(raw) else raw
        check(readable.isNotBlank()) { "The page contains no readable text" }
        val output=ToolText.slice(readable,offset,mapOf("url" to response.url))
        return ToolExecution(output,sources=listOf(mapOf("title" to response.url,"url" to response.url)),
            metadata=mapOf("contentTrusted" to false,"paged" to true,"fetchedBytes" to response.body.size))
    }
    fun search(html: String): ToolExecution {
        check("anomaly.js" !in html && "challenge-form" !in html) { "The search provider requires a browser verification. Try again later or configure Brave Search on the phone." }
        // Linear scan (see HtmlElements): the first five result links, each with the snippet that follows it.
        val sources=HtmlElements.find(html,"a") { RESULT_LINK.containsMatchIn(it) }.take(5).mapNotNull { match ->
            val href=HREF.find(match.attributes)?.groupValues?.get(1)?.let(::entities) ?: return@mapNotNull null
            val url=if("uddg=" in href)java.net.URLDecoder.decode(href.substringAfter("uddg=").substringBefore('&'),"UTF-8") else href
            val uri=runCatching { java.net.URI(url) }.getOrNull() ?: return@mapNotNull null
            if(uri.scheme !in setOf("https","http") || uri.host==null || uri.userInfo!=null || url.length>2048)return@mapNotNull null
            val canonical=uri.toASCIIString();if(canonical.length>2048)return@mapNotNull null
            val stop=html.indexOf("result-link",match.end).let { if(it<0) html.length else it }
            val following=html.substring(match.end,minOf(stop,match.end+12000))
            val snippet=HtmlElements.find(following,"td") { SNIPPET.containsMatchIn(it) }.firstOrNull()?.body?.let(::text).orEmpty()
            mapOf("title" to text(match.body).takeCodePoints(200),"url" to canonical,"snippet" to snippet.take(600))
        }.toList()
        check(sources.isNotEmpty() || "No results" in html || "No more results" in html) { "Search provider returned an unrecognized page. Try again later." }
        return ToolExecution(sources.mapIndexed { index,item->"[${index+1}] ${item["title"]}\n${item["url"]}\n${item["snippet"]}" }.joinToString("\n\n").ifBlank { "No results found." },sources=sources,
            metadata=mapOf("provider" to "DuckDuckGo Lite","resultLimit" to 5,"contentTrusted" to false))
    }
}
