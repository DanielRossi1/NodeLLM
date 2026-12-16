package nodellm.gateway

import nodellm.core.AtomicWrite
import com.google.gson.Gson
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
private val SHA256_HEX = Regex("[0-9a-f]{64}")
/**
 * Private per-user attachment files: original bytes, prepared text and an atomically replaced manifest.
 * Locking: [index] orders quota decisions (create, purge). Each attachment's writes hold its stripe of [locks], so a read never
 * waits for another attachment's fsync. Reads are lock-free: manifests are replaced by atomic rename. Nesting is index, then stripe.
 */
class AttachmentStore(private val root: File, val limits: AttachmentLimits = AttachmentLimits(),
                      private val clock: () -> Long = System::currentTimeMillis,
                      /** Monotonic milliseconds: upload expiry must not follow wall-clock jumps ([clock] only labels creation). */
                      private val ticks: () -> Long = { System.nanoTime() / 1_000_000 },
                      /** Receives the [AtomicWrite] stages of manifest writes; checks use it to slow the fsync. */
                      private val stage: (String) -> Unit = {}) {
    private val gson = Gson()
    private val index = Any()
    /** Lock stripes: an attachment's writes always take the same stripe, so unrelated attachments only rarely wait for each other. */
    private val locks = Array(64) { Any() }
    /** When each attachment entered its current state. A restart forgets it, so the timer starts when the record is first seen. */
    private val stateSince = ConcurrentHashMap<String, Long>()

    private fun user(user: String) = root.resolve(MessageDigest.getInstance("SHA-256").digest(user.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) })
    private fun folder(user: String, id: String): File { UUID.fromString(id); return user(user).resolve(id) }
    fun original(user: String, id: String) = folder(user, id).resolve("original.bin")
    fun prepared(user: String, id: String) = folder(user, id).resolve("prepared.txt")
    /** Normalized RGB PNG of a prepared image; the preparer writes [preparedImagePartial], then [commitImage] publishes it. */
    fun preparedImage(user: String, id: String) = folder(user, id).resolve("prepared.png")
    fun preparedImagePartial(user: String, id: String) = folder(user, id).resolve("prepared.png.partial")

    private fun <T> locked(id: String, work: () -> T): T = synchronized(locks[(id.hashCode() and Int.MAX_VALUE) % locks.size]) { work() }

    fun commitImage(user: String, id: String) = locked(id) {
        val meta = get(user, id) ?: throw NoSuchElementException("Attachment was deleted during preparation")
        check(meta.state == "PREPARING") { "Preparation is not active" }
        AtomicWrite.commit(preparedImagePartial(user, id), preparedImage(user, id), "Could not save the prepared image.")
    }

    fun get(user: String, id: String): AttachmentMeta? = runCatching { folder(user, id) }.getOrNull()
        ?.resolve("meta.json")?.takeIf { it.isFile }?.let { runCatching { gson.fromJson(it.readText(), AttachmentMeta::class.java) }.getOrNull() }

    fun list(user: String): List<AttachmentMeta> = user(user).listFiles()?.filter { it.isDirectory }
        ?.mapNotNull { runCatching { get(user, it.name) }.getOrNull() }?.sortedWith(compareByDescending<AttachmentMeta> { it.createdAt }.thenBy { it.id }) ?: emptyList()

    fun create(user: String, name: String, bytes: Long, sha256: String?): AttachmentMeta {
        require(name.isNotBlank() && name.length <= 128 && name.none { it < ' ' || it == '/' || it == '\\' })
        require(sha256 == null || sha256.matches(SHA256_HEX))
        if (bytes !in 1..limits.fileBytes) throw AttachmentQuota("The file exceeds the ${limits.fileBytes shr 20} MiB limit.", AttachmentQuotaReason.FILE_SIZE)
        synchronized(index) {
            val existing = expireAbandoned(user, list(user))
            val used = storedBytes(user) + reservedBytes(user, existing)
            if (existing.size >= limits.userFiles || used + bytes > limits.userBytes)
                throw AttachmentQuota("Attachment storage is full: delete old attachments.")
            val meta = AttachmentMeta(UUID.randomUUID().toString(), name, bytes, sha256 = sha256, createdAt = clock())
            save(user, meta); stateSince[meta.id] = ticks()
            return meta
        }
    }

    /** Appends one chunk at exactly the received offset; a torn previous write is truncated first. */
    fun append(user: String, id: String, offset: Long, data: ByteArray): AttachmentMeta = locked(id) {
        val meta = get(user, id) ?: throw NoSuchElementException("Attachment not found.")
        if (timedOut(meta, ticks())) { deleteLocked(user, id); throw NoSuchElementException("Attachment not found.") }
        check(meta.state == "UPLOADING") { "Upload already finished." }
        require(offset == meta.received && data.size in 1..limits.chunkBytes && meta.received + data.size <= meta.bytes) {
            "Invalid chunk offset or size: expected offset ${meta.received}."
        }
        RandomAccessFile(original(user, id), "rw").use { file ->
            file.setLength(meta.received); file.seek(meta.received); file.write(data); file.fd.sync()
        }
        meta.copy(received = meta.received + data.size).also { save(user, it) }
    }

    fun update(user: String, id: String, change: (AttachmentMeta) -> AttachmentMeta): AttachmentMeta = locked(id) {
        val before = get(user, id) ?: throw NoSuchElementException("Attachment not found.")
        change(before).also { save(user, it); if (it.state != before.state) stateSince[id] = ticks() }
    }

    fun writePrepared(user: String, id: String, text: String) = locked(id) {
        val meta = get(user, id) ?: throw NoSuchElementException("Attachment was deleted during preparation")
        check(meta.state == "PREPARING") { "Preparation is not active" }
        atomic(prepared(user, id), text.toByteArray())
    }

    /** Clock-based expiry: an UPLOADING or PREPARING record older than [AttachmentLimits.uploadMillis] in that state is abandoned. */
    private fun timedOut(meta: AttachmentMeta, now: Long): Boolean {
        if (meta.state != "UPLOADING" && meta.state != "PREPARING") { stateSince.remove(meta.id); return false }
        return now - stateSince.getOrPut(meta.id) { now } > limits.uploadMillis
    }

    /** One sweep per create: returns the records that remain. Caller holds [index]; each deletion takes the record's stripe. */
    private fun expireAbandoned(user: String, metas: List<AttachmentMeta>): List<AttachmentMeta> {
        val now = ticks()
        return metas.filterNot { meta -> timedOut(meta, now) && locked(meta.id) { reclaimLocked(user, meta.id, now) } }
    }

    /** Deletes the record if it is still timed out under its stripe; true when it is gone. */
    private fun reclaimLocked(user: String, id: String, now: Long): Boolean {
        val current = get(user, id)
        if (current != null && !timedOut(current, now)) return false
        deleteLocked(user, id)
        return true
    }

    /** Deletes every attachment folder of one user, including the manifests. */
    fun purge(user: String) {
        synchronized(index) {
            list(user).forEach { meta -> locked(meta.id) { deleteLocked(user, meta.id) } }
            user(user).takeIf { it.exists() }?.let { check(it.deleteRecursively()) }
        }
    }

    fun delete(user: String, id: String): Boolean = locked(id) { deleteLocked(user, id) }

    private fun deleteLocked(user: String, id: String): Boolean {
        stateSince.remove(id)
        val folder = runCatching { folder(user, id) }.getOrNull() ?: return false
        return folder.isDirectory && folder.deleteRecursively()
    }

    fun sha256(user: String, id: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        original(user, id).inputStream().use { input ->
            val buffer = ByteArray(65_536)
            while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    /** Bytes on disk under the user's folder: manifests, originals and prepared text. */
    private fun storedBytes(user: String): Long = user(user).takeIf { it.isDirectory }?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    /** Declared bytes not yet on disk for uploads in progress, so that parallel uploads cannot exceed the user quota. */
    private fun reservedBytes(user: String, metas: List<AttachmentMeta>): Long =
        metas.filter { it.state == "UPLOADING" }.sumOf { (it.bytes - original(user, it.id).length()).coerceAtLeast(0L) }

    private fun save(user: String, meta: AttachmentMeta) = atomic(folder(user, meta.id).resolve("meta.json"), gson.toJson(meta).toByteArray())
    private fun atomic(target: File, bytes: ByteArray) {
        val parent = target.parentFile!!
        check(parent.isDirectory || parent.mkdirs()) { "Could not create attachment storage." }
        AtomicWrite.write(target, bytes, "Could not save the attachment.", stage = stage)
    }
}
