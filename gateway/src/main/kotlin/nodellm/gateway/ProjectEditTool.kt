package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.ModelTool

/**
 * edit_file: replaces one exact passage of a project file instead of rewriting it, so a small change costs a few
 * generated tokens on a slow phone. The passage must occur exactly once; the base check, read, replace and save happen
 * under the owner's lock. Like every write it follows the master policy and the profile's approval mode.
 */
class ProjectEditTool(private val workspace: UserWorkspace) : NodeTool {
    override val definition = ToolDefinition(NAME, "Edit project files", true, "Replaces one exact passage in your own Work project files")
    override val schema = ModelTool(NAME, "Change part of an existing file of the current Work project by replacing one exact passage. " +
        "Read the file first; copy the old text exactly, with enough lines to be unique. For new files or full rewrites use project.write_file.",
        "path", "Path exactly as listed in the project files.",
        listOf("old_text" to "Exact text currently in the file, appearing once.", "new_text" to "Replacement text (may be empty to delete)."))
    override val readOnly = false
    override val bound = setOf("project")

    override fun validate(arguments: Map<String, String>) {
        val model = ProjectBase.modelArguments(arguments)
        ArgumentRules.keys(model, setOf("path", "old_text", "new_text", "project"))
        ArgumentRules.length("path", model.getValue("path"), 1..160, "Use a path exactly as listed in the project files.")
        ArgumentRules.length("old_text", model.getValue("old_text"), 1..8000, "Copy a shorter unique passage to replace.")
        ArgumentRules.bytes("new_text", model.getValue("new_text"), 32768, "Replace the passage in several smaller edits.")
    }

    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
        validate(arguments)
        val (path, old, new) = Triple(arguments.getValue("path"), arguments.getValue("old_text"), arguments.getValue("new_text"))
        val user = identity.userId; val project = arguments.getValue("project")
        return try {
            val saved = workspace.ownedProjects(user) { writes -> writes.edit(user, project, path, arguments[ProjectBase.BASE_SHA]) { content ->
                val occurrences = occurrences(content, old)
                require(occurrences == 1) {
                    if (occurrences == 0) "The old text was not found in $path. Read the file again and copy the exact passage."
                    else "The old text appears $occurrences times in $path. Include more surrounding lines so it is unique."
                }
                content.replace(old, new)
            } }
            ProjectOutput.saved("Edited $path: replaced ${old.lines().size} line(s) with ${new.lines().size} (version ${saved.get("version").asLong}).", saved)
        } catch (error: ProjectConflict) { ProjectOutput.conflict(error, path) }
        catch (error: ProjectFileNotFound) { ProjectMissingFile.result(workspace, user, project, error) }
        catch (error: IllegalArgumentException) { ToolExecution(error.message ?: "The edit was not applied.", failed = true) }
    }

    /** Counts overlapping matches too: "aa" in "aaa" is two candidate passages, so the edit must not pick one of them. */
    private fun occurrences(text: String, passage: String): Int {
        var count = 0
        var at = text.indexOf(passage)
        while (at >= 0) { count++; at = text.indexOf(passage, at + 1) }
        return count
    }

    companion object { const val NAME = "project.edit_file" }
}
