package nodellm.core

import java.security.MessageDigest

/**
 * What a passed vision self-test was measured on. The verdict holds only while every part is unchanged: the language model
 * file, the projector file, the native runtime and the KV format of the load. Any change makes the key differ, so the full
 * self-test runs again; a pass is never inferred from a different pair or build.
 */
data class VisionVerdictKey(
    val modelSha256: String, val modelBytes: Long, val modelModified: Long,
    val projectorSha256: String, val projectorBytes: Long, val projectorModified: Long,
    /** App version, native library size and mtime and the CPU variant in use: anything that can change the encode path. */
    val runtime: String, val kvFormat: String
) {
    /** Stable text of the key, compared whole; the file name is derived from the model hash only. */
    fun fingerprint(): String = listOf(modelSha256, modelBytes, modelModified, projectorSha256, projectorBytes, projectorModified, runtime, kvFormat)
        .joinToString("\n") { it.toString() }
}

/**
 * Persisted passes of the vision self-test, one file per language model. Only a pass is stored; a failure removes the
 * entry, so the next load tests again. Writes are atomic (see [AtomicWrite]); an unreadable file counts as no verdict.
 */
class VisionVerdictStore(private val records: RecordStore) {
    private fun name(key: VisionVerdictKey): String =
        MessageDigest.getInstance("SHA-256").digest(key.modelSha256.toByteArray()).joinToString("") { "%02x".format(it) }.take(32) + ".verdict"

    /** True when exactly this key passed before. */
    fun passed(key: VisionVerdictKey): Boolean = runCatching { records.read(name(key))?.decodeToString() == key.fingerprint() }.getOrDefault(false)

    fun recordPass(key: VisionVerdictKey) {
        check(records.create()) { "Could not record the vision self-test verdict." }
        records.writeAtomic(name(key), key.fingerprint().toByteArray(), "Could not record the vision self-test verdict.")
    }

    /** Drops the entry of the key's model after a failed self-test or a refused projector. */
    fun forget(key: VisionVerdictKey) { records.delete(name(key)) }
}
