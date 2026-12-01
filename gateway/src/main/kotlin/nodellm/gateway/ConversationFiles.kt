package nodellm.gateway

import java.io.File
import java.io.FileOutputStream

/** All renames stay in one directory. Hooks inject host I/O failures without changing storage policy. */
internal class ConversationFiles(private val fault: (String, String) -> Unit = { _, _ -> }) {
    fun write(file: File, bytes: ByteArray) {
        val temporary = File(file.parentFile, "${file.name}.partial")
        fault(file.name, "write")
        FileOutputStream(temporary).use {
            it.write(bytes); fault(file.name, "sync"); it.fd.sync()
        }
        fault(file.name, "rename")
        check(temporary.renameTo(file)) { "Could not commit conversation journal: ${file.name}" }
        fault(file.name, "committed")
    }
    fun remove(file: File) {
        if (!file.exists()) return
        fault(file.name, "remove")
        check(file.isFile && file.delete()) { "Could not clear conversation journal: ${file.name}" }
    }
}
