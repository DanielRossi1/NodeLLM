package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.ModelTool

/**
 * move_file: renames one file of the bound project. Like a write it needs the master policy and the profile's approval; the
 * source and any replaced target stay in the file history, so the change can be undone. An existing target is refused unless
 * the model passes overwrite "true" explicitly.
 */
class ProjectMoveTool(private val workspace: UserWorkspace) : NodeTool {
    override val definition = ToolDefinition(NAME, "Move project files", true, "Renames or moves one file of your own Work project; the old text stays in the history")
    override val schema = ModelTool(NAME, "Rename or move one text file of the current Work project to a new path, keeping its content. " +
        "Use it for any rename or move (rename, move, rinomina, sposta, rename to, move to) instead of rewriting a file under a new name. Every change is kept in the project history and can be undone. An existing target is replaced only with overwrite \"true\".",
        "path", "Current path exactly as listed in the project files.",
        listOf("to" to "New relative path, at most 160 characters, no .. segments.",
            "overwrite" to "Pass \"true\" only to replace a file that already exists at the new path."), optional = setOf("overwrite"))
    override val readOnly = false
    override val bound = setOf("project")

    override fun validate(arguments: Map<String, String>) {
        val model = ProjectBase.modelArguments(arguments)
        ArgumentRules.keys(model, setOf("path", "to", "project"), setOf("overwrite"))
        ArgumentRules.length("path", model.getValue("path"), 1..160, "Use the current path exactly as listed.")
        ArgumentRules.length("to", model.getValue("to"), 1..160, "Use a relative destination path.")
        require(model["overwrite"] == null || model["overwrite"] == "true" || model["overwrite"] == "false") { "overwrite must be \"true\" or \"false\"" }
    }

    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
        validate(arguments)
        val from = arguments.getValue("path"); val to = arguments.getValue("to"); val user = identity.userId
        val overwrite = arguments["overwrite"] == "true"
        return try {
            val moved = workspace.ownedProjects(user) { it.move(user, arguments.getValue("project"), from, to, arguments[ProjectBase.BASE_SHA], overwrite) }
            val replaced = moved.get("replacedVersion").asLong > 0
            val removed = moved.get("removedSource").asBoolean
            val message = if (removed) "$from was removed because $to already has identical content (version ${moved.get("version").asLong}). " +
                "The text of $from stays in the history."
            else "Moved $from to $to (version ${moved.get("version").asLong})" +
                (if (replaced) ", replacing the file that was there; its text stays in the history." else ".") + " The old path no longer exists."
            ProjectOutput.saved(message, moved).let { it.copy(metadata = it.metadata + mapOf("from" to from, "replaced" to replaced, "removedSource" to removed)) }
        } catch (error: ProjectConflict) { ProjectOutput.conflict(error, from) }
        catch (error: IllegalArgumentException) { ToolExecution(error.message ?: "The move was not applied.", failed = true) }
        catch (error: ProjectFileNotFound) { ProjectMissingFile.result(workspace, user, arguments.getValue("project"), error) }
        catch (error: NoSuchElementException) { ToolExecution(error.message ?: "The project file is not available.", failed = true) }
    }

    companion object { const val NAME = "project.move_file" }
}
