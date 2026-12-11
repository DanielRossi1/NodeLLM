package nodellm.gateway

import java.io.File
import nodellm.core.AtomicWrite

/** All renames stay in one directory. Hooks inject host I/O failures without changing storage policy. */
internal class ConversationFiles(private val fault: (String, String) -> Unit = { _, _ -> }) {
    fun write(file: File, bytes: ByteArray) {
        AtomicWrite.write(file, bytes, "Could not commit conversation journal: ${file.name}") { fault(file.name, it) }
    }
    fun remove(file: File) {
        if (!file.exists()) return
        fault(file.name, "remove")
        check(file.isFile && file.delete()) { "Could not clear conversation journal: ${file.name}" }
    }
}
