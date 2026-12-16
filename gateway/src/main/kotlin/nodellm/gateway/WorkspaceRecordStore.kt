package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.AtomicWrite
import java.io.File
import java.security.MessageDigest

/** Reads and writes one user's workspace records: hashed folder names, size caps, atomic commits, or memory without a root. */
internal class WorkspaceRecordStore(private val root: File?, private val memory: MutableMap<Pair<String,String>,JsonObject>) {
    /** Project text records carry up to a whole file in JSON; every other record keeps the 512 KiB cap. */
    private fun recordLimit(name: String): Int = if (name.startsWith("project.")) ProjectLimits.MAX_FILE_RECORD_BYTES else 524_288
    /** The per-user folder: the lowercase hex SHA-256 of the user id, so no caller-supplied name reaches the filesystem. */
    fun directory(user: String): File? = root?.resolve(MessageDigest.getInstance("SHA-256")
        .digest(user.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) })
    fun readRaw(user: String, name: String): JsonObject? {
        val file = directory(user)?.resolve("$name.json")
        if (file != null) {
            if (!file.exists()) return null
            val limit=recordLimit(name)
            if(file.length()>limit)throw WorkspaceRecordInvalid("Saved workspace record exceeds its limit")
            val bytes=file.readBytes();return WorkspaceRecordInvalid.checked { JsonInput.objectFrom(bytes,limit) }
        }
        return memory[user to name]?.deepCopy()
    }
    fun write(user: String, name: String, value: JsonObject) {
        val bytes = value.toString().toByteArray()
        require(bytes.size <= recordLimit(name))
        val dir = directory(user)
        if (dir == null) { memory[user to name] = value.deepCopy(); return }
        check(dir.isDirectory || dir.mkdirs()) { "Cannot create user storage" }
        AtomicWrite.write(dir.resolve("$name.json"), bytes, "Cannot commit user storage", dir.resolve("$name.partial"))
    }
}
