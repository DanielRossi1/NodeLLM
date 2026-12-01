package nodellm.gateway

import nodellm.core.*

/** The packaged index says when it leaves skills out, so the model knows that skills.read may reach more. */
fun main() {
    val reader = Identity("reader", "native", Role.USER, Scopes.user)
    val names = (1..BuiltinSkills.LISTED + 3).map { "skill-$it" }
    val index = BuiltinSkills(null) { name ->
        when {
            name == "skills/index.txt" -> names.joinToString("\n")
            name.startsWith("skills/") && name.endsWith(".md") -> "---\nname: ${name.removePrefix("skills/").removeSuffix(".md")}\ndescription: Guide. More.\n---\nbody"
            else -> null
        }
    }.index(reader)
    check("3 more skills not listed; use skills.read with an exact name if you know it." in index) { index }
    check(index.lines().count { it.startsWith("- skill-") } == BuiltinSkills.LISTED) { "only the listed skills appear" }
    val whole = BuiltinSkills(null) { name -> if (name == "skills/index.txt") "charts" else if (name == "skills/charts.md") "---\nname: charts\ndescription: Charts.\n---\nbody" else null }
    check("not listed" !in whole.index(reader)) { "a complete index has no notice" }
    // a guessed or differently written name resolves to the exact packaged name; an unknown one lists the valid names.
    val guides = BuiltinSkills(null) { name ->
        when (name) {
            "skills/index.txt" -> "charts\nproject-memory"
            "skills/charts.md" -> "---\nname: charts\ndescription: Charts. More.\n---\nchart body"
            "skills/project-memory.md" -> "---\nname: project-memory\ndescription: Memory. More.\n---\nmemory body"
            else -> null
        }
    }
    check(guides.body(reader, "Charts") == "chart body" && guides.body(reader, "skills/charts.md") == "chart body") { "case and path forms resolve" }
    check(guides.body(reader, "project_memory") == "memory body" && guides.body(reader, " Project Memory ") == "memory body") { "separators resolve" }
    check(BuiltinSkills.canonical("skills/web.md") == "web") { "canonical form" }
    val unknown = runCatching { guides.body(reader, "science") }.exceptionOrNull()
    check(unknown is UnknownSkill && unknown.clientMessage == "Unknown skill: science. Available skills: charts, project-memory.") { "unknown names list the valid ones: $unknown" }
    println("Built-in skill index checks passed: a truncated index says how many skills are left out; names resolve and unknown ones list the valid names")
}
