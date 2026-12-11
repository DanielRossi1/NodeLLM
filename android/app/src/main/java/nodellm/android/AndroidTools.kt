package nodellm.android

import android.content.Context
import nodellm.gateway.*

class AndroidTools(context: Context, private val secret: SearchSecret) : ToolExecutor {
    private val sandbox = SandboxClient(context)
    private val search = WebSearch(secret)
    init { SandboxLanguageSettings.restore(context) }
    override fun definitions() = CodeRunTool.definitions() + listOf(
        ToolDefinition("web.search", "Web search", true, "DuckDuckGo Lite without a key; optional Brave provider"),
        ToolDefinition("web.fetch", "Read web page", true, "Reads public HTTPS text pages; no private network, cookies or credentials"),
        ToolDefinition("deep.research", "Deep research", true, "Multi-step web research by the model, only when you turn it on"))
    override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution = when {
        CodeRunTool.isCodeTool(tool) -> CodeRunTool.resolve(tool, arguments).let { sandbox.run(it.code, it.language.id, cancelled, it.modules) }
        tool == "web.search" -> search.search(arguments.getValue("query"), cancelled)
        tool == "web.fetch" -> search.read(arguments.getValue("url"),ToolText.offset(arguments), cancelled)
        else -> throw ToolUnavailable("Tool unavailable")
    }
}
