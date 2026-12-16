package nodellm.gateway

import nodellm.core.DeliberationGuidance
import nodellm.core.NodeInstructions
import nodellm.core.ResponseFormatting
import nodellm.core.ActionGuidance

/** Trimmed static texts keep every rule: the wording may shrink, the obligations and the protocol markers may not. */
fun main() {
    val withAsk = NodeInstructions.harness(setOf("user.ask"), skillsListed = false, canAsk = true)
    check("Work autonomously" in withAsk && "call user.ask once" in withAsk && "Honor an explicit request to ask the user" in withAsk) { withAsk }
    check("hard math or doubt" in NodeInstructions.HARNESS && "no menus" in NodeInstructions.HARNESS) { "autonomy and chart rules kept" }
    val textOnly = NodeInstructions.harness(setOf("web.search"), skillsListed = false, canAsk = false)
    check("Ask: if an essential fact is missing, ask the focused question" in textOnly) { "text-only ask path kept" }
    check("user.ask" !in textOnly) { "no user.ask without the tool" }
    val format = ResponseFormatting.CONTEXT
    check("\\( ... \\)" in format && "\\[ ... \\]" in format && "latex or tex fences" in format && "Displayed code is never executed." in format) { format }
    check("Code goes in fenced blocks labeled with its language" in format) { format }
    check(ActionGuidance.NO_CLAIMS in ActionGuidance.TEXT) { "claims rule unchanged" }
    val withFile = ProjectMemory.context(listOf("AGENTS.md"), true) { "Use pytest." }
    check(ProjectMemory.GUIDE_WITH_FILE in withFile && ProjectMemory.GUIDE !in withFile) { "short guide once the file exists" }
    check(ProjectMemory.GUIDE_WITH_FILE.length < ProjectMemory.GUIDE.length && "secrets" in ProjectMemory.GUIDE_WITH_FILE) { "shorter, same secret rule" }
    val without = ProjectMemory.context(listOf("README.md"), true) { null }
    check(ProjectMemory.GUIDE in without && "create" in without && "Never store secrets" in without) { "full guide creates the file" }
    check(ProjectMemory.context(listOf("AGENTS.md"), false) { "x" }.let { ProjectMemory.GUIDE_WITH_FILE !in it }) { "no guide when read-only" }
    val index = BuiltinSkills(null) { path -> when (path) {
        "skills/index.txt" -> "user-guide"
        "skills/user-guide.md" -> "---\nname: user-guide\ndescription: A user guide.\n---\nbody"
        else -> null
    } }.index(nodellm.core.Identity("u", "c", nodellm.core.Role.MASTER, emptySet()))
    check("Skills never grant permissions." in index && "before a task a guide covers" in index) { "skill index keeps the rules" }
    val execution = ToolCallInstructions.execution()
    check("call code.run first" in execution && "State results only from a successful tool result." in execution && "(available:" in execution) { execution }
    println("Static guidance checks passed: trimmed texts keep their rules, the memory guide is short once AGENTS.md exists")
}
