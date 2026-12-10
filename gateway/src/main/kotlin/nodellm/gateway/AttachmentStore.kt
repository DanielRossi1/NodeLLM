package nodellm.gateway

import com.google.gson.Gson
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
private val SHA256_HEX = Regex("[0-9a-f]{64}")

data class AttachmentLimits(val fileBytes: Long = 16L shl 20, val userBytes: Long = 64L shl 20, val userFiles: Int = 64,
                            val chunkBytes: Int = AttachmentRoutes.RAW_CHUNK_BYTES, val characters: Int = 400_000, val pages: Int = 200,
                            /** An upload declared but not completed within this time is deleted and stops counting. */
                            val uploadMillis: Long = 60L * 60_000,
                            val image: ImageLimits = ImageLimits())

data class AttachmentMeta(val id: String, val name: String, val bytes: Long, val received: Long = 0, val sha256: String? = null,
                          val state: String = "UPLOADING", val kind: String? = null,
                          val mime: String? = null, val pages: Int? = null, val characters: Int? = null,
                          val usable: Boolean = false, val reason: String? = null, val createdAt: Long = System.currentTimeMillis(),
                          /** Prepared image size after EXIF orientation and downscale; null for documents. */
                          val width: Int? = null, val height: Int? = null)

enum class AttachmentQuotaReason { FILE_SIZE, STORAGE }
class AttachmentQuota(message: String, val reason: AttachmentQuotaReason = AttachmentQuotaReason.STORAGE) : IllegalStateException(message)

/** Private per-user attachment files: original bytes, prepared text and an atomically replaced manifest. */
class AttachmentStore(private val root: File, val limits: AttachmentLimits = AttachmentLimits(),
                      private val clock: () -> Long = System::currentTimeMillis,
                      /** Monotonic milliseconds: upload expiry must not follow wall-clock jumps ([clock] only labels creation). */
                      private val ticks: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val gson = Gson()
    private val uploadStarted = HashMap<String, Long>()

    private fun user(user: String) = root.resolve(MessageDigest.getInstance("SHA-256").digest(user.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) })
    private fun folder(user: String, id: String): File { UUID.fromString(id); return user(user).resolve(id) }
    fun original(user: String, id: String) = folder(user, id).resolve("original.bin")
    fun prepared(user: String, id: String) = folder(user, id).resolve("prepared.txt")
    /** Normalized RGB PNG of a prepared image; the preparer writes [preparedImagePartial], then [commitImage] publishes it. */
    fun preparedImage(user: String, id: String) = folder(user, id).resolve("prepared.png")
    fun preparedImagePartial(user: String, id: String) = folder(user, id).resolve("prepared.png.partial")

    @Synchronized fun commitImage(user: String, id: String) {
        val meta = get(user, id) ?: throw NoSuchElementException("Attachment was deleted during preparation")
        check(meta.state == "PREPARING") { "Preparation is not active" }
        check(preparedImagePartial(user, id).renameTo(preparedImage(user, id))) { "Could not save the prepared image." }
    }

    @Synchronized fun get(user: String, id: String): AttachmentMeta? = runCatching { folder(user, id) }.getOrNull()
        ?.resolve("meta.json")?.takeIf { it.isFile }?.let { runCatching { gson.fromJson(it.readText(), AttachmentMeta::class.java) }.getOrNull() }

    @Synchronized fun list(user: String): List<AttachmentMeta> = user(user).listFiles()?.filter { it.isDirectory }
        ?.mapNotNull { runCatching { get(user, it.name) }.getOrNull() }?.sortedByDescending { it.createdAt } ?: emptyList()

    @Synchronized fun create(user: String, name: String, bytes: Long, sha256: String?): AttachmentMeta {
        require(name.isNotBlank() && name.length <= 128 && name.none { it < ' ' || it == '/' || it == '\\' })
        require(sha256 == null || sha256.matches(SHA256_HEX))
        if (bytes !in 1..limits.fileBytes) throw AttachmentQuota("The file exceeds the ${limits.fileBytes shr 20} MiB limit.", AttachmentQuotaReason.FILE_SIZE)
        expireAbandoned(user)
        val existing = list(user)
        if (existing.size >= limits.userFiles || existing.sumOf { it.bytes } + bytes > limits.userBytes)
            throw AttachmentQuota("Attachment storage is full: delete old attachments.")
        val meta = AttachmentMeta(UUID.randomUUID().toString(), name, bytes, sha256 = sha256, createdAt = clock())
        save(user, meta); uploadStarted[meta.id] = ticks()
        return meta
    }

    /** Appends one chunk at exactly the received offset; a torn previous write is truncated first. */
    @Synchronized fun append(user: String, id: String, offset: Long, data: ByteArray): AttachmentMeta {
        expireAbandoned(user)
        val meta = get(user, id) ?: throw NoSuchElementException("Attachment not found.")
        check(meta.state == "UPLOADING") { "Upload already finished." }
        require(offset == meta.received && data.size in 1..limits.chunkBytes && meta.received + data.size <= meta.bytes) {
            "Invalid chunk offset or size: expected offset ${meta.received}."
        }
        RandomAccessFile(original(user, id), "rw").use { file ->
            file.setLength(meta.received); file.seek(meta.received); file.write(data); file.fd.sync()
        }
        return meta.copy(received = meta.received + data.size).also { save(user, it) }
    }

    @Synchronized fun update(user: String, id: String, change: (AttachmentMeta) -> AttachmentMeta): AttachmentMeta =
        change(get(user, id) ?: throw NoSuchElementException("Attachment not found.")).also { save(user, it) }

    @Synchronized fun writePrepared(user: String, id: String, text: String) {
        val meta=get(user,id) ?: throw NoSuchElementException("Attachment was deleted during preparation")
        check(meta.state=="PREPARING") { "Preparation is not active" }
        atomic(prepared(user,id),text.toByteArray())
    }

    /** Uploads still UPLOADING after [AttachmentLimits.uploadMillis] are removed with their bytes, freeing quota. */
    private fun expireAbandoned(user: String) {
        val now = ticks() // An upload from before a restart has no start tick: its budget begins when first seen.
        list(user).forEach { meta ->
            if (meta.state != "UPLOADING") uploadStarted.remove(meta.id)
            else if (now - uploadStarted.getOrPut(meta.id) { now } > limits.uploadMillis) delete(user, meta.id)
        }
    }

    /** Deletes every attachment folder of one user, including the manifests. */
    @Synchronized fun purge(user: String) { user(user).takeIf { it.exists() }?.let { check(it.deleteRecursively()) } }

    @Synchronized fun delete(user: String, id: String): Boolean {
        val folder = runCatching { folder(user, id) }.getOrNull() ?: return false
        uploadStarted.remove(id)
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

    private fun save(user: String, meta: AttachmentMeta) = atomic(folder(user, meta.id).resolve("meta.json"), gson.toJson(meta).toByteArray())
    private fun atomic(target: File, bytes: ByteArray) {
        val parent = target.parentFile!!
        check(parent.isDirectory || parent.mkdirs()) { "Could not create attachment storage." }
        val partial = parent.resolve(target.name + ".partial")
        java.io.FileOutputStream(partial).use { it.write(bytes); it.fd.sync() }
        check(partial.renameTo(target)) { "Could not save the attachment." }
    }
}
