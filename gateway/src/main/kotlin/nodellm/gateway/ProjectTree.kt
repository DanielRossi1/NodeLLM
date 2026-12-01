package nodellm.gateway

/** A file of a Work project as the model may see it: its relative path and size, never its content. */
data class ProjectFileEntry(val path: String, val bytes: Long)

/** Relative project path rule shared by writes and listings: no empty, "." or ".." segments, no control or special characters. */
internal fun isProjectPath(value: String): Boolean = value.length in 1..160 && value.split('/').all { it.isNotEmpty() && it !in setOf(".", "..") } &&
    value.none { it < ' ' || it == '\\' || it == ':' }

/**
 * Compact file tree of a Work project, so the model knows the files without a tool call. Bounded by count and characters,
 * sorted by path, truncated with a count of hidden files, and wrapped as data: names never grant permissions.
 */
object ProjectTree {
    const val MAX_LISTED = 60
    const val MAX_CHARACTERS = 2_000
    const val GUIDE = "The project file list below is current. For a question about which files exist, answer from it directly " +
        "without a tool call. Call project.read_file only to read a file's content, with a path exactly as listed. Call project.list_files for the rest."

    fun render(entries: List<ProjectFileEntry>): String {
        val valid = entries.filter { it.bytes >= 0 && isProjectPath(it.path) }.distinctBy { it.path }.sortedBy { it.path }
        if (valid.isEmpty()) return "The project has no files yet."
        val lines = ArrayList<String>()
        var used = 0
        for (entry in valid) {
            val line = "- ${entry.path} (${size(entry.bytes)})"
            if (lines.size >= MAX_LISTED || used + line.length + 1 > MAX_CHARACTERS) break
            lines += line
            used += line.length + 1
        }
        val hidden = valid.size - lines.size
        if (hidden > 0) lines += "... $hidden more files not listed; project.list_files pages through them"
        return "Project files (${valid.size} total, sorted by path):\n" + UntrustedBlock.wrap(lines.joinToString("\n"))
    }

    internal fun size(bytes: Long): String = if (bytes < 1024) "$bytes B" else "${(bytes + 1023) / 1024} KiB"
}
