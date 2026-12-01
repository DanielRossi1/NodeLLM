package nodellm.android

import nodellm.gateway.*
import java.net.URLEncoder

/** Key-free search is the default. Explicit Brave configuration remains optional. */
class WebSearch(private val secret: SearchSecret) {
    private val public=PublicHttps()
    fun search(query: String,cancelled: ()->Boolean): ToolExecution = try {
        if(secret.configured())BraveSearch(secret).run(query,cancelled)
        else {
            val response=public.get("https://lite.duckduckgo.com/lite/?q=${URLEncoder.encode(query,"UTF-8")}",cancelled)
            check(response.status==200) { "Search provider unavailable (HTTP ${response.status}). Try again later." }
            WebText.search(response.body.toString(Charsets.UTF_8))
        }
    } catch(error: Exception) { throw ToolUnavailable(error.message?.take(500) ?: "Search failed. Check the network.") }
    fun read(url: String,offset: Int,cancelled: ()->Boolean): ToolExecution = try { WebText.page(public.get(url,cancelled),offset) }
        catch(error: Exception) { throw ToolUnavailable(WebText.failure(url,error.message)) }
}
