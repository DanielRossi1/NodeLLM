package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.Role
import nodellm.core.Scopes

/** Packaged guides guide1..guide4; each body differs, so reads are not treated as repeated results. */
private fun guides(path: String): String? = when {
    path == "skills/index.txt" -> (1..4).joinToString("\n") { "guide$it" }
    path.startsWith("skills/guide") -> "---\nname: ${path.removePrefix("skills/").removeSuffix(".md")}\ndescription: Test guide for the read budget.\n---\nBody of $path."
    else -> null
}

/** Regression (23 November, phone): a greeting made the model read guides twice, tripling the prompt. A run admits at most
 *  [SkillReadBudget.MAXIMUM] guide reads; later reads are refused without execution and the model still answers. */
fun main() {
    ConversationFixture(skillReader = BuiltinSkills { path -> guides(path) }).use { fixture ->
        var reads = 0
        fixture.answer = { _, parameters -> if (parameters.tools.isEmpty()) "Hello!" else "<function name=\"skills.read\"><param name=\"name\">guide${++reads}</param></function>" }
        val run = fixture.terminal(fixture.submit(tokens = 512, tools = listOf("skills.read")))
        val results = fixture.turns.last().first.filter { it.role == "tool" }
        val refused = results.count { "Skill read limit reached" in it.content }
        val admitted = results.size - refused
        check(run["state"].asString == "COMPLETED" && run["output"].asString == "Hello!") { run.toString() }
        check(admitted == SkillReadBudget.MAXIMUM && refused >= 1) { "admitted=$admitted refused=$refused" }
    }
    val index = BuiltinSkills { java.io.File("node-skills").resolve(it).takeIf { file -> file.isFile }?.readText() }.index(Identity("reader", "native", Role.USER, Scopes.user))
    check("greetings" in index && "small talk" in index && "name argument" in index) { "the index must forbid guide reads for greetings" }
    println("Skill read budget checks passed: at most ${SkillReadBudget.MAXIMUM} guide reads per run, the answer still completes")
}
