package nodellm.core

import com.google.gson.Gson
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Measured thread counts for one [TuningIdentity] key, with the evidence that chose them. */
data class TuningEntry(val schema: Int, val key: String, val decode: Int, val batch: Int, val measuredAtMillis: Long,
                       val evidence: List<CandidateEvidence>, val stopReason: String)

/** One JSON file per key in [directory]. Writes are atomic; unreadable or inconsistent files are ignored, never thrown. */
class TuningCache(private val directory: File) {
    private val gson = Gson()

    @Synchronized fun get(key: String): TuningEntry? {
        if (!key.matches(KEY_PATTERN)) return null
        val file = File(directory, "$key.json")
        if (!file.isFile || file.length() > MAX_BYTES) return null
        return runCatching { gson.fromJson(file.readText(Charsets.UTF_8), TuningEntry::class.java) }.getOrNull()
            ?.takeIf { it.schema == SCHEMA && it.key == key && it.decode in 1..32 && it.batch in 1..32 && it.stopReason == COMPLETE }
    }

    @Synchronized fun put(entry: TuningEntry) {
        require(entry.key.matches(KEY_PATTERN) && entry.schema == SCHEMA && entry.decode in 1..32 && entry.batch in 1..32 && entry.stopReason == COMPLETE)
        check(directory.isDirectory || directory.mkdirs()) { "Could not create the tuning directory" }
        val bytes = gson.toJson(entry).toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES)
        val partial = File(directory, "${entry.key}.partial")
        FileOutputStream(partial).use { it.write(bytes); it.fd.sync() }
        Files.move(partial.toPath(), File(directory, "${entry.key}.json").toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    @Synchronized fun remove(key: String) {
        require(key.matches(KEY_PATTERN))
        File(directory, "$key.json").delete()
    }

    companion object {
        /** Stop reason of a sweep in which every phase was fully measured; only such entries are served. Older files stay readable. */
        const val COMPLETE = "complete"
        const val SCHEMA = 2
        const val MAX_BYTES = 64 * 1024
        private val KEY_PATTERN = Regex("[a-f0-9]{64}")
    }
}
