package nodellm.gateway

/**
 * Spellings of a project path that name the same file: "./a.py" and "tests\\a.py" become "a.py" and "tests/a.py". Only path
 * arguments of project tools and code runs change (a call with a "project" argument, or a code tool), and only before the
 * tool sees them; the project path rule itself stays strict.
 */
internal object ToolArgumentAliases {
    private val pathKeys = setOf("path", "to")

    fun normalize(tool: String, arguments: Map<String, String>): Map<String, String> {
        if (BrowserArguments.isBrowser(tool)) return BrowserArguments.normalize(tool, arguments)
        if (!CodeRunTool.isCodeTool(tool) && "project" !in arguments) return arguments
        return arguments.mapValues { (key, value) -> if (key in pathKeys) canonical(value) else value }
    }

    /** Removes leading "./" segments and turns Windows separators into "/"; any other text is left for the path rule to judge. */
    internal fun canonical(path: String): String {
        var text = path.replace('\\', '/')
        while (text.startsWith("./")) text = text.removePrefix("./")
        return text
    }
}
