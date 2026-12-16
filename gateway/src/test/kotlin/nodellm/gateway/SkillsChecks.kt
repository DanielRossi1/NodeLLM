package nodellm.gateway

import nodellm.core.*
import java.io.File
import java.nio.file.Files

/** No packaged guides are shipped: their operational rules live in NodeInstructions.HARNESS, while learned user skills stay readable. */
fun main() {
    val reader = Identity("reader", "native", Role.USER, Scopes.user)
    val packagedDirectory = File("node-skills/skills")
    check(packagedDirectory.listFiles { file -> file.extension == "md" || file.name == "index.txt" }.isNullOrEmpty()) { "packaged skill assets must not ship" }
    val noPackaged = BuiltinSkills { null }
    check(noPackaged.skills.isEmpty() && noPackaged.reserved().isEmpty() && noPackaged.index(reader).isEmpty()) { "no packaged skills, no index" }
    // The detail of each tool lives in its description: the model reads it only when that tool is offered.
    val harness = NodeInstructions.HARNESS + listOf(CodeRunTool.schema().description, CsvTool.schema.description, ChartTool.schema.description,
        DiagramTool.schema.description, ProjectWriteTool.schema.description).joinToString("\n")
    check(harness.startsWith("You are NodeLLM") && "not a product of any other company" in harness) { "harness identity stays NodeLLM" }
    for (phrase in listOf(
        "web.search", "web.fetch", "[Source title](https://...)", "nextOffset", "Snippets are leads only",
        "MicroPython 1.29", "Each run stops after 7 seconds, with 16 MiB of memory, 16 KiB of output and 32 KiB of source.",
        "every test_ function", "data.csv", "never by splitting on commas", "documents.read",
        "never advance by an assumed character count", "chart type is bar, line or pie", "series at most six",
        "Diagram nodes are at most 40", "AGENTS.md", "never secrets", "Keep README useful",
        "CHANGELOG newest-first", "use emoji only when the user does",
        "Listed skills are procedural guides", "skills.create"
    )) check(phrase in harness) { "harness lost packaged-guide rule: $phrase" }
    check(listOf("charts", "code", "data-analysis", "documents", "web", "project-memory", "project-files").none { noPackaged.reserved().contains(it) }) { "removed guide names stay unreserved" }

    val directory = Files.createTempDirectory("builtin-skill-admin").toFile()
    val learnedDirectory = Files.createTempDirectory("learned-skill-harness").toFile()
    try {
        val reply = SkillAdminRoutes(SkillLibrary(directory)) { noPackaged.skills.map { mapOf("name" to it.name, "description" to it.description) } }
            .handle("GET", "/api/admin/skills", byteArrayOf())!!
        val data = JsonInput.objectFrom(reply.body.toByteArray())
        check(data.getAsJsonArray("skills").size() == 0 && data.getAsJsonArray("builtinSkills").size() == 0) { "administration lists no packaged guides" }

        val learned = ModelSkills(learnedDirectory)
        learned.save(ModelSkills.Entry("budget-notes", "Budget notes.", "Step 1: list incomes.", 1, "master"), emptySet())
        val skills = BuiltinSkills(learned) { null }
        check(skills.body(reader, "budget-notes") == "Step 1: list incomes.") { "learned user skill stays readable" }
        check(runCatching { skills.body(reader, "charts") }.exceptionOrNull() is ClientSafeFailure) { "removed packaged name is unknown" }
        check(BuiltinSkills.parse("x", "---\nname: y\ndescription: mismatched name is ignored\n---\nbody") == null)

        val master = Identity("master", "native", Role.MASTER, Scopes.user)
        val policy = ToolPolicy(mapOf(BuiltinSkills.NAME to Decision.ALLOW))
        val broker = ToolBroker(policy, object : ToolExecutor {
            override fun definitions() = emptyList<ToolDefinition>()
            override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = error("platform tool not expected")
        }, { true }, skills = skills)
        try {
            check(broker.definitions(master).single { it["id"] == BuiltinSkills.NAME }["available"] == true)
            val run = broker.submit(master, BuiltinSkills.NAME, mapOf("name" to "budget-notes"), "ask")
            awaitConversationCheck { broker.result(master, run["id"] as String)?.get("state") == "COMPLETED" }
            check((broker.result(master, run["id"] as String)!!["result"] as ToolExecution).output == "Step 1: list incomes.")
            val missing = broker.submit(master, BuiltinSkills.NAME, mapOf("name" to "charts"), "ask")
            awaitConversationCheck { broker.result(master, missing["id"] as String)?.get("state") == "FAILED" }
            val reason = broker.result(master, missing["id"] as String)!!["error"] as String
            check("Unknown skill: charts" in reason && "Available skills: budget-notes" in reason) { "removed name must not be offered: $reason" }
            check(runCatching { broker.submit(master, BuiltinSkills.NAME, mapOf("name" to "budget-notes", "extra" to "x")) }.isFailure)
            policy.configure(master, Channel.NATIVE, BuiltinSkills.NAME, Decision.DENY)
            check(runCatching { broker.submit(master, BuiltinSkills.NAME, mapOf("name" to "budget-notes"), "auto_allowed") }.exceptionOrNull() is ToolDenied)
        } finally { broker.close() }
    } finally { directory.deleteRecursively(); learnedDirectory.deleteRecursively() }
    println("Skills checks passed: no packaged guides ship, harness carries their rules, learned skills readable, unknown and denied refused")
}
