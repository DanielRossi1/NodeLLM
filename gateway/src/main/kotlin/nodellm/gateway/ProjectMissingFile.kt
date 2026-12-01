package nodellm.gateway

/** A project path with no file behind it. [stale] means the model's token names a file that was deleted or moved away. */
internal class ProjectFileNotFound(val path: String, val stale: Boolean = false) : NoSuchElementException(
    if (stale) "${path.take(160)} does not exist (deleted or never created)" else "File not found: ${path.take(160)}")

/** Client-safe messages for missing project files: the model gets the path it asked for and up to [MAX_LISTED] real paths. */
internal object ProjectMissingFile {
    const val MAX_LISTED = 20

    /** "a, b, c" for at most [MAX_LISTED] paths, then the count left over; explicit text when the project is empty. */
    fun listing(existing: List<String>): String {
        if (existing.isEmpty()) return "none, the project has no files yet"
        val shown = existing.take(MAX_LISTED).joinToString(", ")
        val rest = existing.size - MAX_LISTED
        return if (rest > 0) "$shown, and $rest more" else shown
    }

    fun message(path: String, existing: List<String>, stale: Boolean = false): String =
        if (stale) "${path.take(160)} does not exist (deleted or never created). Existing files: ${listing(existing)}."
        else "File not found: ${path.take(160)}. Existing files: ${listing(existing)}."

    /** Paths of [project] for the message; an unreadable list is reported as empty rather than hiding the missing-file text. */
    fun existing(workspace: UserWorkspace, userId: String, project: String): List<String> =
        runCatching { workspace.projectFiles(userId, project).map { it.path } }.getOrDefault(emptyList())

    /** The failed tool result for a write-side tool (edit, delete, move) that names a missing path. */
    fun result(workspace: UserWorkspace, userId: String, project: String, error: ProjectFileNotFound): ToolExecution =
        ToolExecution(message(error.path, existing(workspace, userId, project), error.stale), failed = true, metadata = mapOf("path" to error.path))

    /** The client-safe failure thrown by a tool that reads a missing path. */
    fun failure(workspace: UserWorkspace, userId: String, project: String, error: ProjectFileNotFound): ToolInputFailure =
        ToolInputFailure(message(error.path, existing(workspace, userId, project), error.stale))
}
