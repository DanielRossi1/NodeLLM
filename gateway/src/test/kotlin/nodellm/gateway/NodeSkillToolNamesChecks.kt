package nodellm.gateway

import nodellm.core.NodeInstructions

/** The system harness cites only real tool names and the real code-run limits; a legacy or invented tool name fails here. */
fun main() {
    val known = (CodeRunTool.NAMES + listOf(ProjectWriteTool.NAME, ProjectWriteTool.READ, ProjectListTool.NAME, ProjectEditTool.NAME,
        ProjectMoveTool.NAME, ProjectDeleteTool.NAME, DocumentReadTool.NAME, BuiltinSkills.NAME, ModelSkills.CREATE, UserQuestion.NAME,
        ChatSearchTool.NAME, KnowledgeSearchTool.NAME, CsvTool.NAME)).toSet()
    fun exists(name: String) = name in known || ModelToolCatalog.description(name) != null
    val families = setOf("code", "python", "data", "documents", "project", "skills", "web", "user", "chat", "knowledge", "deep", "mcp")
    val fileSuffixes = setOf("md", "txt", "json", "toml", "csv", "py", "js", "lua", "sql", "html", "svg", "png", "pdf")
    val token = Regex("`([a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*)`")
    val plainToken = Regex("\\b([a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*)\\b")
    for (match in (token.findAll(NodeInstructions.HARNESS) + plainToken.findAll(NodeInstructions.HARNESS))) {
        val name = match.groupValues[1]
        val toolLike = (name.substringBefore('.') in families) && name.substringAfter('.') !in fileSuffixes
        check(!toolLike || exists(name)) { "harness cites $name, which is not a tool of this node" }
    }
    val limits = SandboxLanguages.all.first().limits
    val sentence = "Each run stops after ${limits.externalTimeoutMs / 1000} seconds, with ${limits.memoryBytes / (1024 * 1024)} MiB of memory, " +
        "${limits.outputBytes / 1024} KiB of output and ${limits.sourceBytes / 1024} KiB of source."
    check(sentence in CodeRunTool.schema().description && sentence == CodeRunTool.limitSentence()) { "code.run limits differ from SandboxLanguages: $sentence" }
    check(!NodeInstructions.HARNESS.contains("code.execute") && !NodeInstructions.HARNESS.contains("python.execute"))
    println("Node skill tool name checks passed: system harness cites existing tools and the code-run limits")
}
