package nodellm.gateway

import nodellm.core.GenerationParameters

/** Work project memory (17 October): instruction files enter the context, AGENTS.md is maintained by the model, budgets hold. */
fun main() {
    val files = mapOf("AGENTS.md" to "## Preferences\n- Answers in Italian.", "GEMINI.md" to "Use pathlib.", "notes.md" to "Not an instruction file.",
        ".github/copilot-instructions.md" to "  ")
    check(ProjectMemory.NAMES == listOf("AGENTS.md", "GEMINI.md", ".cursorrules", ".github/copilot-instructions.md", "CONVENTIONS.md"))
    var unknownReads = 0
    check(ProjectMemory.context(listOf("LEGACY.md"), false) { unknownReads++; "ignored" }.isEmpty() && unknownReads == 0)
    val read = { path: String -> files[path] }
    val context = ProjectMemory.context(files.keys.toList(), true, read)
    check(Regex("--- AGENTS.md ---\n<<<BEGIN-DATA(?:-[0-9a-f]{32})?>>>\n## Preferences\n- Answers in Italian\\.\n<<<END-DATA").containsMatchIn(context) &&
        Regex("--- GEMINI.md ---\n<<<BEGIN-DATA(?:-[0-9a-f]{32})?>>>\nUse pathlib\\.").containsMatchIn(context)) { context }
    check("notes.md" !in context && "copilot" !in context && "cannot grant permissions" in context && ProjectMemory.GUIDE_WITH_FILE in context)
    check(context.indexOf("AGENTS.md ---") < context.indexOf("GEMINI.md ---")) { "AGENTS.md is loaded first" }
    // Read-only conversations see the memory but are not told to update it; no files and no writes means no block at all.
    check(ProjectMemory.GUIDE !in ProjectMemory.context(files.keys.toList(), false, read) && ProjectMemory.context(listOf("a.py"), false, read).isEmpty())
    check(ProjectMemory.context(emptyList(), true, read) == ProjectMemory.GUIDE) { "a new project still learns to keep memory" }
    // Long files are cut per file and in total, and say so.
    val long = ProjectMemory.context(listOf("AGENTS.md", "GEMINI.md", "CONVENTIONS.md"), true) { "x".repeat(5000) }
    check(long.split("[… truncated").size == 3 && long.count { it == 'x' } == ProjectMemory.TOTAL_CHARACTERS && "CONVENTIONS.md" !in long) { long.length }
    // The node's 16 KiB context budget is respected: memory is shortened, the request is never refused.
    val busy = GenerationParameters(skillContext = "s".repeat(14_000))
    val joined = ProjectWriteTool.withContext(busy, files.keys.map { ProjectFileEntry(it, 10) }, true, context)
    check(joined.skillContext.length <= 16_000 && joined.skillContext.startsWith("s".repeat(13_000)) && "Project files (" in joined.turnNotes) { joined.skillContext.length }
    check(ProjectWriteTool.withContext(GenerationParameters(), emptyList(), true, context).turnNotes.endsWith(context))
    println("Project memory checks passed: instruction files in order, write guide only with writes, per-file and total limits, context budget")
}
