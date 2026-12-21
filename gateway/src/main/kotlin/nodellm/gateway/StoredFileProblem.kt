package nodellm.gateway

import nodellm.core.RecordStore

/** A stored settings file the node could not read. The text is fixed and safe to show the master: no file content is copied into it. */
internal class StoredFileUnreadable(message: String) : IllegalStateException(message)

/**
 * What a stored MCP file does when it is damaged: reading treats it as absent, the problem is kept for the admin page and logged once
 * per distinct problem, and the damaged bytes are copied to "<name>.corrupt" before anything is written over them. The file is never
 * deleted or silently overwritten.
 */
internal class StoredFileProblem(private val label: String) {
    @Volatile var current: String? = null; private set

    /** Records [error] for the stored file [name]; the first report of a given text is printed to the log. */
    fun report(name: String, error: Throwable, consequence: String = "The node ignores it until it is fixed or removed") {
        val text = "$label could not be read: ${(error as? StoredFileUnreadable)?.message ?: "it is not valid ${name} data"}. " +
            "$consequence (a copy ${name}.corrupt is kept before it is rewritten)."
        if (current != text) System.err.println("NodeLLM: $text")
        current = text
    }
    fun clear() { current = null }

    /** Copies the unreadable record [name] of [records] beside itself before a write replaces it; an identical earlier copy is reused. */
    fun preserve(records: RecordStore, name: String, readable: () -> Unit) {
        val bytes = records.read(name) ?: return
        if (runCatching(readable).isSuccess) return
        val copy = generateSequence(0) { it + 1 }.map { if (it == 0) "$name.corrupt" else "$name.corrupt.$it" }
            .first { records.read(it).let { existing -> existing == null || existing.contentEquals(bytes) } }
        if (records.read(copy) == null) records.writeAtomic(copy, bytes, "Could not keep a copy of the unreadable $name")
    }
}
