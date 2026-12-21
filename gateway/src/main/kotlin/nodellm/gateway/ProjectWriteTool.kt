package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.ModelTool

/**
 * Lets the model read and create or replace text files in the caller's own Work project. The project is bound by
 * the server from the conversation (never chosen by the model); the master policy decides each call. Reading has no
 * effect outside the conversation; every write is approved under the profile's approval mode.
 */
object ProjectWriteTool {
    const val NAME = "project.write_file"
    const val READ = "project.read_file"
    val names = setOf(NAME, READ)
    val definition = ToolDefinition(NAME, "Project files", true, "Creates or replaces text files in your own Work projects")
    val readDefinition = ToolDefinition(READ, "Project file reading", true, "Reads text files of your own Work projects; read-only")
    val schema = ModelTool(NAME, "Create or replace one text file in the user's current Work project. Use it when the user asks " +
        "to create, write, save or update a file or document. To rename or move a file, use project.move_file instead, never write a copy and delete the old one. Every change is kept in the project history and can be undone. After a successful write, don't read the file back unless needed.",
        "path", "Relative file path, e.g. docs/notes.md or src/main.py. At most 160 characters, no .. segments.",
        listOf("content" to "Complete text of the file, at most 32 KiB. It replaces the file if it already exists."))
    val readSchema = ModelTool(READ, "Read the current content of one file of the user's current Work project, before explaining, " +
        "testing or changing it. Read every page before replacing a file; if the call limit prevents that, explain the limit and do not overwrite it.", "path", "Path exactly as listed in the project files.", listOf("offset" to "Character offset as a decimal string. Start at 0, then use nextOffset from the result."),optional=setOf("offset"),types=mapOf("offset" to nodellm.core.ArgumentType.Integer(0,9_999_999)))

    /** Node context for project conversations: the model saves what the user may keep as files, as a developer keeps project files. */
    const val CONTEXT = "You are working in the user's Work coding project. Save a program, script, configuration or document the user may keep " +
        "with $NAME (clear relative path, complete content), then explain it briefly; don't paste the whole file in your reply too. " +
        "To change an existing file, read it with $READ, then replace only the changed passage with project.edit_file; use $NAME for new files " +
        "or full rewrites. To rename or move a file, use ${ProjectMoveTool.NAME}, not a copy. For a quick question with no file to keep, just answer."
    /**
     * The fixed rule stays in the system message. The file list and the project notes change whenever a turn writes or
     * renames a file, so they go to the latest user turn: the system prefix of a Work conversation stays byte-stable.
     */
    fun withContext(parameters: nodellm.core.GenerationParameters, entries: List<ProjectFileEntry> = emptyList(), canWrite: Boolean=true, memory: String = ""): nodellm.core.GenerationParameters {
        val rule = if (canWrite) CONTEXT else "This is a read-only Work conversation. Read project files as needed; writing is not available in this request."
        val system = listOf(parameters.skillContext.take(maxOf(0, 16_000 - rule.length - 2)), rule).filter { it.isNotBlank() }.joinToString("\n\n")
        val volatile = listOf(ProjectTree.GUIDE, ProjectTree.render(entries), memory).filter { it.isNotBlank() }.joinToString("\n\n")
        return parameters.copy(skillContext = system, turnNotes = listOf(parameters.turnNotes, volatile).filter { it.isNotBlank() }.joinToString("\n\n"))
    }

    fun validate(arguments: Map<String, String>) {
        val model = ProjectBase.modelArguments(arguments)
        ArgumentRules.keys(model, setOf("path", "content", "project"))
        ArgumentRules.length("path", model.getValue("path"), 1..160, "Use a relative file path such as src/main.py.")
        ArgumentRules.bytes("content", model.getValue("content"), 32768,
            "Split the file into smaller parts: write the first part with $NAME, then add the rest with ${ProjectEditTool.NAME}.")
    }
    fun validateRead(arguments: Map<String, String>) {
        ArgumentRules.keys(arguments, setOf("path", "project"), setOf("offset"))
        ArgumentRules.length("path", arguments.getValue("path"), 1..160, "Use a path exactly as listed in the project files.")
        ToolText.offset(arguments)
    }

    internal fun execute(workspace: UserWorkspace, identity: Identity, arguments: Map<String, String>): ToolExecution {
        validate(arguments)
        val path = arguments.getValue("path")
        return try {
            val saved = workspace.ownedProjects(identity.userId) { it.write(identity.userId, arguments.getValue("project"), path,
                arguments.getValue("content"), arguments[ProjectBase.BASE_SHA]) }
            ProjectOutput.saved("Saved $path (${saved.get("bytes").asLong} bytes, version ${saved.get("version").asLong}) in the project files.", saved)
        } catch (error: ProjectConflict) { ProjectOutput.conflict(error, path) }
        // A refused path, NUL text or file/folder clash is a failed result the model can read and fix, not "Tool failed.".
        catch (error: IllegalArgumentException) { ToolExecution(error.message ?: "The file was not saved.", failed = true) }
    }
    internal fun read(workspace: UserWorkspace, identity: Identity, arguments: Map<String, String>): ToolExecution {
        validateRead(arguments)
        val path = arguments.getValue("path")
        val project = arguments.getValue("project")
        // Regression (17 October, phone): the model retried "/workspace" three times. The error names the real files.
        val file = try { workspace.ownedProjects(identity.userId) { it.read(identity.userId, project, path) } } catch (error: RuntimeException) {
            if (error is ProjectFileNotFound) throw ProjectMissingFile.failure(workspace, identity.userId, project, error)
            if (error !is IllegalArgumentException && error !is NoSuchElementException) throw error
            throw ToolInputFailure("${error.message}. Use a path exactly as listed. Existing files: ${ProjectMissingFile.listing(ProjectMissingFile.existing(workspace, identity.userId, project))}.")
        }
        val content=file.get("content").asString
        val version = file.get("version").asLong; val sha = file.get("sha256").asString
        return ToolExecution(ToolText.slice(content,ToolText.offset(arguments),mapOf("path" to path,"version" to version,"sha256" to sha)),
            metadata = mapOf("path" to path, "version" to version, "sha256" to sha))
    }
}
