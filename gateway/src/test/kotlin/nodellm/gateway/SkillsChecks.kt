package nodellm.gateway

import nodellm.core.*
import java.io.File

/** Packaged node skills: index only in the prompt, full text through a read-only tool, master policy respected. */
fun main() {
    val root = File("node-skills")
    val skills = BuiltinSkills { name -> File(root, name).takeIf { it.isFile }?.readText() }
    val reader = Identity("reader", "native", Role.USER, Scopes.user)
    check("guides, not tools" in skills.index(reader) && "name argument" in skills.index(reader) && skills.index(reader).length < 1200)
    val names = File(root, "skills/index.txt").readLines().filter { it.isNotBlank() }
    check("skill-creator" !in names && runCatching { skills.body(reader,"skill-creator") }.isFailure)
    check(skills.skills.map { it.name } == names) { "every indexed skill must parse: ${skills.skills.map { it.name }} vs $names" }
    check(skills.skills.all { it.description.length in 20..300 && it.body.isNotBlank() && it.body.toByteArray().size<=32768 })
    val directory=java.nio.file.Files.createTempDirectory("builtin-skill-admin").toFile()
    try {
        val reply=SkillAdminRoutes(SkillLibrary(directory)) { skills.skills.map { mapOf("name" to it.name,"description" to it.description) } }.handle("GET","/api/admin/skills",byteArrayOf())!!
        val data=JsonInput.objectFrom(reply.body.toByteArray())
        check(data.getAsJsonArray("skills").size()==0 && data.getAsJsonArray("builtinSkills").size()==names.size)
    } finally { directory.deleteRecursively() }
    val index = skills.index(reader)
    check(names.all { "- $it: " in index } && "skills.read" in index && index.length < 2000) { "the prompt carries a short index, not the skills" }
    check("```chart" in skills.body(reader,"charts") && "MicroPython" in skills.body(reader,"code") && "Apache" !in skills.body(reader,"charts"))
    check("When no chart was requested" in skills.body(reader,"charts"))
    check("never override a requested chart or a request to ask a question first" in skills.body(reader,"charts"))
    check(runCatching { skills.body(reader,"../index") }.isFailure && runCatching { skills.body(reader,"unknown") }.isFailure)
    check(BuiltinSkills.parse("x", "---\nname: y\ndescription: mismatched name is ignored\n---\nbody") == null)
    check(BuiltinSkills { null }.index(reader).isEmpty(), { "no packaged skills, no index" })

    // Reading is read-only: no approval even when the profile asks before every tool; the master can still deny it.
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val policy = ToolPolicy(mapOf(BuiltinSkills.NAME to Decision.ALLOW))
    val broker = ToolBroker(policy, object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = error("platform tool not expected")
    }, { true }, skills = skills)
    try {
        check(broker.definitions(master).single { it["id"]==BuiltinSkills.NAME }["available"]==true)
        check(broker.definitions(master).single { it["id"]==UserQuestion.NAME }["available"]==false)
        val run = broker.submit(master, BuiltinSkills.NAME, mapOf("name" to "charts"), "ask")
        awaitConversationCheck { broker.result(master, run["id"] as String)?.get("state") == "COMPLETED" }
        val result = broker.result(master, run["id"] as String)!!["result"] as ToolExecution
        check(result.output == skills.body(reader,"charts") && broker.pending(master, Channel.NATIVE).isEmpty())
        val missing = broker.submit(master, BuiltinSkills.NAME, mapOf("name" to "nope"), "ask")
        awaitConversationCheck { broker.result(master, missing["id"] as String)?.get("state") == "FAILED" }
        // The model must see why a name failed and which names exist: a generic "Tool failed." made it answer a greeting off-target.
        val reason = broker.result(master, missing["id"] as String)!!["error"] as String
        check("Unknown skill: nope" in reason && "charts" in reason && "web" in reason && "skill-creator" !in reason) { "unhelpful error: $reason" }
        check(runCatching { skills.body(reader, "nope") }.exceptionOrNull() is ClientSafeFailure)
        check(runCatching { broker.submit(master, BuiltinSkills.NAME, mapOf("name" to "charts", "extra" to "x")) }.isFailure)
        policy.configure(master, Channel.NATIVE, BuiltinSkills.NAME, Decision.DENY)
        check(runCatching { broker.submit(master, BuiltinSkills.NAME, mapOf("name" to "charts"), "auto_allowed") }.exceptionOrNull() is ToolDenied)
    } finally { broker.close() }
    println("Skills checks passed: packaged index parses, short prompt index, full text on demand, read-only without approval, unknown and denied refused")
}
