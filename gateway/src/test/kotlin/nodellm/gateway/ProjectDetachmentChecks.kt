package nodellm.gateway

/** Regression: a chat whose Work project was deleted runs as a plain chat, never as an error. */
fun main() {
    val live = setOf("kept")
    check(ProjectDetachment.resolve(null, { true }) { "unused" } == null)
    check(ProjectDetachment.resolve("gone", { it in live }) { "unused" } == null) { "deleted project is detached" }
    check(ProjectDetachment.resolve("kept", { it in live }) { "entries" } == ("kept" to "entries"))
    // Owned at the check, but deleted before its entries are read: still a plain chat.
    check(ProjectDetachment.resolve<String>("racing", { true }) { throw NoSuchElementException("deleted") } == null)
    val projectTools = setOf("project.read_file", "project.write_file", "code.run")
    val requested = listOf("project.read_file", "skills.read", "code.run", "knowledge.search")
    check(ProjectDetachment.tools(requested, null) { it in projectTools } == listOf("skills.read", "knowledge.search")) { "project tools dropped" }
    check(ProjectDetachment.tools(requested, "kept") { it in projectTools } == requested) { "live project keeps its tools" }
    println("Project detachment checks passed: deleted or racing projects become plain chats; live projects keep their tools")
}
