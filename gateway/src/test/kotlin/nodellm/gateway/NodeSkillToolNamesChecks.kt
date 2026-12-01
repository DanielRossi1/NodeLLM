package nodellm.gateway

import java.io.File

/** Packaged skills cite only real tool names and the real code-run limits; a legacy or invented tool name fails here. */
fun main() {
    val known = (CodeRunTool.NAMES + listOf(ProjectWriteTool.NAME, ProjectWriteTool.READ, ProjectListTool.NAME, ProjectEditTool.NAME,
        ProjectMoveTool.NAME, ProjectDeleteTool.NAME, DocumentReadTool.NAME, BuiltinSkills.NAME, ModelSkills.CREATE, UserQuestion.NAME,
        ChatSearchTool.NAME, KnowledgeSearchTool.NAME, CsvTool.NAME)).toSet()
    fun exists(name: String) = name in known || ModelToolCatalog.description(name) != null
    // A dotted name of one of these families is a tool citation; other dotted words (pytest.raises, package.json) are not.
    val families = setOf("code", "python", "data", "documents", "project", "skills", "web", "user", "chat", "knowledge", "deep", "mcp")
    val fileSuffixes = setOf("md", "txt", "json", "toml", "csv", "py", "js", "lua", "sql", "html", "svg", "png", "pdf")
    val token = Regex("`([a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*)`")
    val files = File("node-skills/skills").listFiles { file -> file.name.endsWith(".md") }!!.sorted()
    check(files.isNotEmpty()) { "no packaged skills found" }
    for (file in files) for (match in token.findAll(file.readText())) {
        val name = match.groupValues[1]
        val toolLike = (name.substringBefore('.') in families) && name.substringAfter('.') !in fileSuffixes
        check(!toolLike || exists(name)) { "${file.name} cites ${name}, which is not a tool of this node" }
    }
    val limits = SandboxLanguages.all.first().limits
    val sentence = "Each run stops after ${limits.externalTimeoutMs / 1000} seconds, with ${limits.memoryBytes / (1024 * 1024)} MiB of memory, " +
        "${limits.outputBytes / 1024} KiB of output and ${limits.sourceBytes / 1024} KiB of source."
    check(sentence in File("node-skills/skills/code.md").readText()) { "code.md limits differ from SandboxLanguages: $sentence" }
    check(!File("node-skills/skills/code.md").readText().contains("code.execute") && !File("node-skills/skills/code.md").readText().contains("python.execute"))
    println("Node skill tool name checks passed: ${files.size} packaged skills cite existing tools and the code-run limits")
}
