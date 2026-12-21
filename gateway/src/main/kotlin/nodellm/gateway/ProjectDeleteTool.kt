package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.ModelTool

/**
 * delete_file: removes one file of the bound project after the master policy approves it. The last text is kept in the
 * file history before the removal, so the user can restore it. Approval depends on the call; see [DestructiveCalls].
 */
class ProjectDeleteTool(private val workspace: UserWorkspace) : NodeTool {
    override val definition = ToolDefinition(NAME, "Delete project files", true, "Deletes one file of your own Work project; its last text stays in the history")
    override val schema = ModelTool(NAME, "Delete one file of the current Work project. A file the user owns needs the user's approval first; " +
        "a file you created in this run is deleted on the spot. The deleted text is kept in the project history and can be restored.",
        "path", "Path exactly as listed in the project files.")
    override val readOnly = false
    override val bound = setOf("project")

    override fun validate(arguments: Map<String, String>) {
        val model = ProjectBase.modelArguments(arguments)
        ArgumentRules.keys(model, setOf("path", "project"))
        ArgumentRules.length("path", model.getValue("path"), 1..160, "Use a path exactly as listed in the project files.")
    }

    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
        validate(arguments)
        val path = arguments.getValue("path"); val user = identity.userId
        return try {
            workspace.ownedProjects(user) { it.delete(user, arguments.getValue("project"), path, arguments[ProjectBase.BASE_SHA]) }
            ToolExecution("Deleted $path from the project files. Its last text stays in the file history.", metadata = mapOf("path" to path))
        } catch (error: ProjectConflict) { ProjectOutput.conflict(error, path) }
        catch (error: ProjectFileNotFound) { ProjectMissingFile.result(workspace, user, arguments.getValue("project"), error) }
        catch (error: NoSuchElementException) { ToolExecution(error.message ?: "The project file is not available.", failed = true) }
    }

    companion object { const val NAME = "project.delete_file" }
}
