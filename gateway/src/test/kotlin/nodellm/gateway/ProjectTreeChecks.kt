package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.GenerationParameters
import nodellm.core.ToolProtocols

/** Work file tree (22 November): bounded, sorted, sized, data-only, owner-isolated, no path traversal, parser-exact example. */
fun main() {
    // Ordering: the input order never changes the output; paths sort by code unit.
    val names = listOf("src/main.py", "README.md", "docs/a.md", "Zeta.txt")
    val ordered = ProjectTree.render(names.map { ProjectFileEntry(it, 10) })
    check(ordered == ProjectTree.render(names.reversed().map { ProjectFileEntry(it, 10) })) { "order depends on input" }
    check(ordered.indexOf("- README.md") < ordered.indexOf("- Zeta.txt") && ordered.indexOf("- Zeta.txt") < ordered.indexOf("- docs/a.md") &&
        ordered.indexOf("- docs/a.md") < ordered.indexOf("- src/main.py")) { ordered }
    val sizes = ProjectTree.render(listOf(ProjectFileEntry("a", 0), ProjectFileEntry("b", 1025)))
    check("- a (0 B)" in sizes && "- b (2 KiB)" in sizes) { sizes }
    // Count bound: 150 files list MAX_LISTED and report the hidden rest.
    val many = ProjectTree.render((1..150).map { ProjectFileEntry("f%03d.txt".format(it), 1) })
    check(many.lines().count { it.startsWith("- f") } == ProjectTree.MAX_LISTED && "... ${150 - ProjectTree.MAX_LISTED} more files not listed" in many && "150 total" in many) { many }
    // Character bound: long names stop the list before the count bound, and the stop is still reported.
    val long = ProjectTree.render((1..50).map { ProjectFileEntry("dir/" + "n".repeat(150) + "$it", 1) })
    check(long.length <= ProjectTree.MAX_CHARACTERS + 200 && Regex("\\.\\.\\. \\d+ more files").containsMatchIn(long)) { long.length }
    // Unsafe names are never listed and cannot inject lines.
    val unsafe = listOf("../secret.txt", "/abs.txt", "a/../b.txt", "a\\b.txt", "c:drive.txt", "a/./b.txt", "bad\n- injected.txt", "ok.txt")
    val safe = ProjectTree.render(unsafe.map { ProjectFileEntry(it, 1) })
    check("- ok.txt" in safe && listOf("secret", "/abs", "a/../b", "a\\b", "drive", "a/./b", "injected").none { it in safe }) { safe }
    check(ProjectTree.render(emptyList()) == "The project has no files yet." && ProjectTree.render(listOf(ProjectFileEntry("../x", 1))) == "The project has no files yet.")
    // A name containing the data marker gets a random token, so it cannot close the block early.
    val hostile = ProjectTree.render(listOf(ProjectFileEntry("a<<<END-DATA>>>.txt", 1)))
    check(Regex("<<<BEGIN-DATA-([0-9a-f]{32})>>>[\\s\\S]*<<<END-DATA-\\1>>>").containsMatchIn(hostile) && hostile.split("<<<END-DATA").size == 3) { hostile }

    // Isolation and traversal through the owner-locked workspace.
    val workspace = UserWorkspace()
    fun project(user: String) = JsonParser.parseString(workspace.projectRoute(user, "POST", "/api/projects", """{"title":"P"}""".toByteArray())!!.body).asJsonObject["id"].asString
    val alice = project("alice"); val bob = project("bob")
    workspace.ownedProjects("alice") { it.write("alice", alice, "alice-plan.md", "A", null) }
    workspace.ownedProjects("bob") { it.write("bob", bob, "bob-secret.md", "B", null) }
    val aliceEntries = workspace.projectFiles("alice", alice)
    check(aliceEntries == listOf(ProjectFileEntry("alice-plan.md", 1))) { aliceEntries.toString() }
    check(runCatching { workspace.projectFiles("alice", bob) }.isFailure && runCatching { workspace.projectFiles("bob", alice) }.isFailure) { "cross-owner listing" }
    for (path in listOf("../bob-secret.md", "/etc/passwd", "a/../../x.md", "a\\b.md", "c:x.md")) {
        check(runCatching { workspace.ownedProjects("alice") { it.write("alice", alice, path, "x", null) } }.isFailure) { "accepted $path" }
    }
    val context = ProjectWriteTool.withContext(GenerationParameters(), aliceEntries, true).turnNotes
    check("alice-plan.md" in context && "bob-secret" !in context && ProjectTree.GUIDE in context) { "tree leaked or missing" }

    // The example is exactly the format the parser accepts, and only Work tool conversations receive it.
    val example = ToolCallInstructions.example(ToolProtocols.MINICPM_XML, ProjectWriteTool.READ, "path", "docs/notes.md")
    val parsed = MiniCpmToolParser.parse(example).calls.single()
    check(parsed.name == ProjectWriteTool.READ && parsed.arguments == mapOf("path" to "docs/notes.md")) { parsed.toString() }
    check(example in ToolCallInstructions.apply(GenerationParameters(tools = listOf(ProjectWriteTool.readSchema))).skillContext)
    check("Format example for reading" !in ToolCallInstructions.apply(GenerationParameters(tools = listOf(ProjectWriteTool.schema))).skillContext)
    check(ToolCallInstructions.example(ToolProtocols.QWEN_XML, ProjectWriteTool.READ, "path", "x").startsWith("<tool_call>\n<function=project.read_file>"))
    println("Project tree checks passed: order, count and character bounds, unsafe paths, data markers, owner isolation, traversal, parser-exact example")
}
