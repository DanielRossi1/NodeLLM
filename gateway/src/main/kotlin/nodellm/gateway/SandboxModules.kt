package nodellm.gateway

/**
 * Project files a Work path run may import. The frame is read by the native runtimes (native/sandbox-modules.h): the first record
 * has an empty name and carries the entry path; each later record is one project file of the run's language, by project path.
 * Sizes are counted in UTF-8 bytes. Only files of the same language are sent, never other project content.
 */
internal object SandboxModules {
    const val MAX_FILES = 128
    const val MAX_BYTES = 262_144

    /** Frame text: "<nameBytes> <sourceBytes>\n<name><source>" per record. Records after the entry are sorted by path. */
    fun frame(entry: String, files: Map<String, String>): String = buildString {
        for ((name, source) in listOf("" to entry) + files.toSortedMap().map { it.key to it.value }) {
            append(name.toByteArray().size).append(' ').append(source.toByteArray().size).append('\n').append(name).append(source)
        }
    }

    /** The other project files of [language] that a run of [entry] can import. Refuses projects beyond the frame limits, explicitly. */
    fun collect(workspace: UserWorkspace, userId: String, project: String, language: SandboxLanguage, entry: String): Map<String, String> {
        if (!language.modules) return emptyMap()
        val paths = workspace.projectFiles(userId, project).map { it.path }
            .filter { it != entry && SandboxLanguages.byFileName(it)?.id == language.id }
        require(paths.size <= MAX_FILES) {
            "This project has ${paths.size} ${language.label} files; a run can import at most $MAX_FILES. Keep the code in fewer files or run it with code and language."
        }
        val files = workspace.ownedProjects(userId) { writes -> paths.associateWith { writes.read(userId, project, it).get("content").asString } }
        val bytes = files.values.sumOf { it.toByteArray().size }
        require(bytes <= MAX_BYTES) { "The ${language.label} files of this project total $bytes bytes; a run can import at most $MAX_BYTES." }
        return files
    }
}
