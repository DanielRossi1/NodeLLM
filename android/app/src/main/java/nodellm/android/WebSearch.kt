package nodellm.android

import nodellm.gateway.*

/** Key-free search is the default. Explicit Brave configuration remains optional. Network access goes through [PublicWeb]. */
class WebSearch(private val secret: SearchSecret, private val web: PublicWeb = PublicWeb()) {
    fun search(query: String,cancelled: ()->Boolean): ToolExecution = try {
        if(secret.configured())BraveSearch(secret).run(query,cancelled)
        else web.searchLite(query,cancelled)
    } catch(error: Exception) { throw ToolUnavailable(error.message?.take(500) ?: "Search failed. Check the network.") }
    fun read(url: String,offset: Int,cancelled: ()->Boolean): ToolExecution = try { web.read(url,offset,cancelled) }
        catch(error: Exception) { throw ToolUnavailable(WebText.failure(url,error.message)) }
}
