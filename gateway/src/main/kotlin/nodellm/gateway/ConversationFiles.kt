package nodellm.gateway

import nodellm.core.RecordStore

/** All renames stay in one namespace. Hooks inject host I/O failures without changing storage policy. */
internal class ConversationFiles(private val fault: (String, String) -> Unit = { _, _ -> }) {
    fun write(records: RecordStore, name: String, bytes: ByteArray) {
        records.writeAtomic(name, bytes, "Could not commit conversation journal: $name") { fault(name, it) }
    }
    fun remove(records: RecordStore, name: String) {
        if (!records.exists(name)) return
        fault(name, "remove")
        check(records.delete(name)) { "Could not clear conversation journal: $name" }
    }
}
