package nodellm.gateway

import com.google.gson.JsonObject
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

internal class ProjectTransferBusy : RuntimeException("Too many project transfers are active. Finish or cancel one, or retry after 10 minutes.")
internal class ProjectOffset : RuntimeException("Import offset changed. Restart the import.")

/**
 * Owner-bound, expiring buffers for project archives in both directions. Chunks are base64 of 30 KiB, a multiple of
 * three bytes, so the client can concatenate the encoded pieces; each request stays under the 64 KiB body limit.
 * Bounded: four sessions in total and two per owner, each at most one archive (512 KiB).
 */
internal class ProjectTransfers(private val now: () -> Long = System::currentTimeMillis) {
    companion object {
        const val CHUNK_BYTES = 30_720
        const val CHUNK_CHARACTERS = 40_960
        const val EXPIRY_MILLIS = 600_000L
        const val MAX_SESSIONS = 4
        const val MAX_PER_OWNER = 2
    }
    private class Session(val owner: String, val export: Boolean, val name: String, val bytes: ByteArray, val digest: String,
                          var received: Int, var touched: Long)
    private val sessions = HashMap<String, Session>()

    @Synchronized fun openExport(owner: String, name: String, content: ByteArray): JsonObject {
        val id = admit(owner)
        val digest = sha256(content)
        sessions[id] = Session(owner, true, name, content, digest, content.size, now())
        return JsonObject().apply {
            addProperty("id", id); addProperty("fileName", name); addProperty("bytes", content.size)
            addProperty("sha256", digest); addProperty("chunkBytes", CHUNK_BYTES)
        }
    }

    @Synchronized fun exportChunk(owner: String, id: String, offset: Int): JsonObject {
        val session = session(owner, id)
        require(session.export && offset >= 0 && offset < session.bytes.size && offset % CHUNK_BYTES == 0) { "Invalid archive offset" }
        val end = minOf(session.bytes.size, offset + CHUNK_BYTES)
        return JsonObject().apply {
            addProperty("base64", Base64.getEncoder().encodeToString(session.bytes.copyOfRange(offset, end)))
            addProperty("next", end); addProperty("done", end == session.bytes.size)
        }
    }

    @Synchronized fun openImport(owner: String, title: String, total: Int, digest: String): JsonObject {
        if (total > ProjectLimits.MAX_ARCHIVE_BYTES) throw ProjectLimit("Archives are limited to 4 MiB")
        require(total > 0) { "The archive is empty" }
        require(digest.matches(Regex("[a-f0-9]{64}"))) { "The archive checksum must be a SHA-256 hex digest" }
        val id = admit(owner)
        sessions[id] = Session(owner, false, title, ByteArray(total), digest, 0, now())
        return JsonObject().apply { addProperty("id", id); addProperty("chunkBytes", CHUNK_BYTES) }
    }

    @Synchronized fun appendImport(owner: String, id: String, offset: Int, base64: String): JsonObject {
        val session = session(owner, id)
        require(!session.export) { "Use an import session for uploads" }
        if (offset != session.received) throw ProjectOffset()
        val bytes = Base64.getDecoder().decode(base64)
        require(bytes.size in 1..CHUNK_BYTES) { "Each chunk must hold 1 to 30 KiB" }
        require(session.received + bytes.size <= session.bytes.size) { "The archive exceeds its declared size" }
        bytes.copyInto(session.bytes, session.received)
        session.received += bytes.size
        return JsonObject().apply { addProperty("next", session.received) }
    }

    /** Title and verified bytes of a completed import; the session stays open until the caller closes it. */
    @Synchronized fun completedImport(owner: String, id: String): Pair<String, ByteArray> {
        val session = session(owner, id)
        require(!session.export && session.received == session.bytes.size) { "The archive upload is incomplete" }
        require(sha256(session.bytes) == session.digest) { "Archive checksum mismatch. Export the project again." }
        return session.name to session.bytes
    }

    @Synchronized fun close(owner: String, id: String) { session(owner, id); sessions.remove(id) }

    private fun admit(owner: String): String {
        val cutoff = now() - EXPIRY_MILLIS
        sessions.entries.removeAll { it.value.touched < cutoff }
        if (sessions.size >= MAX_SESSIONS || sessions.values.count { it.owner == owner } >= MAX_PER_OWNER) throw ProjectTransferBusy()
        return UUID.randomUUID().toString()
    }

    /** Another owner's or an expired session is reported as missing, so ids never reveal other owners. */
    private fun session(owner: String, id: String): Session {
        val session = sessions[id]?.takeIf { it.owner == owner } ?: throw NoSuchElementException("Transfer unavailable")
        if (now() - session.touched > EXPIRY_MILLIS) { sessions.remove(id); throw NoSuchElementException("Transfer expired") }
        session.touched = now()
        return session
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
}
