package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.ModelTool

/**
 * list_files: pages through every file of the current project, beyond the short list in the context. Read-only: it
 * reveals only paths and sizes of the bound project, never content.
 */
class ProjectListTool(private val workspace: UserWorkspace) : NodeTool {
    override val definition = ToolDefinition(NAME, "Project file listing", true, "Lists the files of your own Work project, with paging; read-only")
    override val schema = ModelTool(NAME, "List the files of the current Work project, sorted by path, $PAGE per page. Use prefix to list one " +
        "folder, and offset with the nextOffset value of the previous result to read the next page.",
        "prefix", "Optional path prefix such as src/, at most 160 characters.",
        listOf("offset" to "Start index as a decimal string; 0 for the first page."), optional = setOf("prefix", "offset"), types = mapOf("offset" to nodellm.core.ArgumentType.Integer(0, 9_999_999)))
    override val readOnly = true
    override val bound = setOf("project")

    override fun validate(arguments: Map<String, String>) {
        ArgumentRules.keys(arguments, setOf("project"), setOf("prefix", "offset"))
        ArgumentRules.length("prefix", arguments["prefix"].orEmpty(), 0..160, "Use a shorter folder prefix.")
        ToolText.offset(arguments)
    }

    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
        validate(arguments)
        val prefix = arguments["prefix"].orEmpty(); val offset = ToolText.offset(arguments)
        val matching = workspace.projectFiles(identity.userId, arguments.getValue("project")).filter { it.path.startsWith(prefix) }.sortedBy { it.path }
        if (matching.isEmpty()) return ToolExecution("No project files${if (prefix.isEmpty()) "" else " start with $prefix"}. The project has no files there yet.")
        val page = matching.drop(offset).take(PAGE)
        val next = offset + page.size
        val lines = UntrustedBlock.wrap(page.joinToString("\n") { "- ${it.path} (${ProjectTree.size(it.bytes)})" })
        val header = "Files ${offset + 1}-${offset + page.size} of ${matching.size}${if (prefix.isEmpty()) "" else " under $prefix"}, sorted by path:"
        val footer = if (next < matching.size) "\nnextOffset: $next" else ""
        return ToolExecution("$header\n$lines$footer")
    }

    companion object { const val NAME = "project.list_files"; const val PAGE = 50 }
}
