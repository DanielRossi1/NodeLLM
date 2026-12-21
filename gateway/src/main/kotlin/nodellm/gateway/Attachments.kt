package nodellm.gateway

import nodellm.core.ChatMessage
import nodellm.core.ImageInput
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Platform-specific preparation: PDF text and, only with verified vision, image input. */
interface AttachmentPreparer {
    /** Null when the loaded runtime accepts images, otherwise the reason shown to the user. */
    fun visionUnavailable(): String?
    fun pdf(file: File, limits: AttachmentLimits): ExtractedText
    /** Decodes [file] within [limits] and writes a normalized RGB PNG to [output]; throws [DocumentRejected] when unusable. */
    fun image(file: File, output: File, limits: ImageLimits): PreparedImage
}

/** Marks an expanded attachment block; ModelToolCatalog keys the data tools on it. */
const val ATTACHMENT_ID_PREFIX = "Attachment ID: "

object TextOnlyPreparer : AttachmentPreparer {
    override fun visionUnavailable() = "The active model does not accept images."
    override fun pdf(file: File, limits: AttachmentLimits): ExtractedText = throw DocumentRejected("PDF reading is unavailable on this server.")
    override fun image(file: File, output: File, limits: ImageLimits): PreparedImage = throw DocumentRejected("Image preparation is unavailable on this server.")
}

/** Upload lifecycle, background preparation and expansion of attachment IDs into user turns. */
class Attachments(val store: AttachmentStore, private val preparer: AttachmentPreparer = TextOnlyPreparer,
                  private val executor: Executor = Executors.newSingleThreadExecutor { Thread(it, "nodellm-attachments").apply { isDaemon = true } },
                  completionPermits: Int = 2, private val busyTimeoutMillis: Long = 5_000) {
    /** Global bound on concurrent completion checks: each one reads the upload, so parallel requests must not multiply memory. */
    private val completionGate = Semaphore(completionPermits)
    private sealed interface Verdict {
        data class Failed(val reason: String) : Verdict
        data class Typed(val type: AttachmentSniffer.Type) : Verdict
    }

    val images = AttachmentImages(store) { preparer.visionUnavailable() }

    /** Null when the loaded runtime accepts images (the capability the API publishes); otherwise why not. */
    fun imageInputReason(): String? = preparer.visionUnavailable()

    fun view(meta: AttachmentMeta): Map<String, Any?> {
        val reason = if (meta.kind == "image" && meta.state == "READY") preparer.visionUnavailable() else meta.reason
        return mapOf("id" to meta.id, "name" to meta.name, "kind" to meta.kind, "mime" to meta.mime, "bytes" to meta.bytes,
            "received" to meta.received, "state" to meta.state, "pages" to meta.pages, "characters" to meta.characters,
            "usable" to (meta.state == "READY" && reason == null), "reason" to reason, "createdAt" to meta.createdAt,
            "width" to meta.width, "height" to meta.height)
    }

    fun registerGenerated(user: String, png: ByteArray): String { // generated PNGs enter the same store/quota/preview path as uploads
        val (width, height) = pngDimensions(png)
        val meta = receive(user, "generated.png", png)
        store.update(user, meta.id) { it.copy(state = "PREPARING", kind = "image", mime = "image/png", width = width, height = height) }
        store.preparedImagePartial(user, meta.id).writeBytes(png); store.commitImage(user, meta.id)
        store.update(user, meta.id) { it.copy(state = "READY", usable = true) }; return meta.id
    }

    /**
     * Keeps a picture a tool produced in [user]'s own store, through the upload path (checksum, quota, decode and normalization),
     * and returns it as model input. Preparation runs here, not in the background, so the result is READY or null. A picture
     * that cannot be prepared (quota, undecodable) is deleted again and gives null: the caller still has the tool's text.
     */
    fun keepProduced(user: String, image: ToolImage, tool: String): ImageInput? {
        var id: String? = null
        return try {
            val meta = receive(user, "$tool-image", image.bytes); id = meta.id
            finish(user, meta.id) { it.copy(state = "PREPARING", kind = "image", mime = image.mime) }
            prepare(user, meta.id)
            images.input(user, meta.id)
        } catch (_: RuntimeException) { null }.also { if (it == null) id?.let { stale -> runCatching { store.delete(user, stale) } } }
    }

    private fun receive(user: String, name: String, bytes: ByteArray): AttachmentMeta {
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        var meta = store.create(user, name, bytes.size.toLong(), sha); var offset = 0
        while (offset < bytes.size) { val end = minOf(offset + store.limits.chunkBytes, bytes.size); meta = store.append(user, meta.id, offset.toLong(), bytes.copyOfRange(offset, end)); offset = end }
        return meta
    }

    private fun pngDimensions(png: ByteArray): Pair<Int, Int> {
        require(png.size >= 24 && png[0] == 0x89.toByte() && png[1] == 0x50.toByte() && png[2] == 0x4E.toByte() && png[3] == 0x47.toByte()) { "Generated output is not a PNG." }
        fun be32(at: Int) = ((png[at].toInt() and 0xFF) shl 24) or ((png[at + 1].toInt() and 0xFF) shl 16) or ((png[at + 2].toInt() and 0xFF) shl 8) or (png[at + 3].toInt() and 0xFF)
        return be32(16).takeIf { it in 1..4096 }?.let { w -> be32(20).takeIf { it in 1..4096 }?.let { h -> w to h } } ?: throw IllegalArgumentException("Generated image has invalid dimensions.")
    }

    fun complete(user: String, id: String): AttachmentMeta {
        val meta = store.get(user, id) ?: throw NoSuchElementException("Attachment not found.")
        check(meta.state == "UPLOADING") { "Upload already finished." }
        require(meta.received == meta.bytes) { "Incomplete upload: received ${meta.received} of ${meta.bytes} bytes." }
        return when (val verdict = withPermit { inspect(user, id, meta) }) {
            is Verdict.Failed -> finish(user, id) { it.copy(state = "FAILED", reason = verdict.reason) }
            is Verdict.Typed -> {
                val preparing = finish(user, id) { it.copy(state = "PREPARING", kind = verdict.type.kind, mime = verdict.type.mime) }
                executor.execute { prepare(user, id) }
                preparing
            }
        }
    }

    private fun inspect(user: String, id: String, meta: AttachmentMeta): Verdict {
        if (meta.sha256 != null && store.sha256(user, id) != meta.sha256)
            return Verdict.Failed("The received file does not match the declared checksum.")
        return try {
            AttachmentSniffer.detect(store.original(user, id))?.let { Verdict.Typed(it) }
                ?: Verdict.Failed("Unsupported format: use text, PDF, DOCX, ODT or a PNG, JPEG or WebP image.")
        } catch (rejected: DocumentRejected) {
            Verdict.Failed(rejected.message ?: "The document was rejected.")
        }
    }

    private fun <T> withPermit(work: () -> T): T {
        if (!completionGate.tryAcquire(busyTimeoutMillis, TimeUnit.MILLISECONDS))
            throw IllegalStateException("Attachment checks are busy: retry in a moment.")
        try { return work() } finally { completionGate.release() }
    }

    /** Leaves UPLOADING under the store lock: of two concurrent completions only one wins and schedules preparation. */
    private fun finish(user: String, id: String, change: (AttachmentMeta) -> AttachmentMeta) = store.update(user, id) {
        check(it.state == "UPLOADING") { "Upload already finished." }; change(it)
    }

    private fun prepare(user: String, id: String) {
        val meta = store.get(user, id)?.takeIf { it.state == "PREPARING" } ?: return
        runCatching {
            if (meta.kind == "image") {
                val image = preparer.image(store.original(user, id), store.preparedImagePartial(user, id), store.limits.image)
                store.commitImage(user, id)
                store.update(user, id) { it.copy(state = "READY", width = image.width, height = image.height) }
            }
            else {
                val file = store.original(user, id)
                val extracted = if (meta.mime == "application/pdf") preparer.pdf(file, store.limits)
                    else DocumentText.extract(file, meta.mime!!, store.limits.characters)
                store.writePrepared(user, id, extracted.text)
                store.update(user, id) { it.copy(state = "READY", characters = extracted.text.length, pages = extracted.pages) }
            }
        }.onFailure { error ->
            runCatching { store.preparedImagePartial(user, id).delete() }
            val reason = (error as? DocumentRejected)?.message ?: "Document preparation failed."
            runCatching { store.update(user, id) { it.copy(state = "FAILED", reason = reason) } }
        }
    }

    /**
     * Inlines owned, usable documents into their user turns ([budget] characters are shared among them) and attaches READY images
     * as typed inputs of the same turn. Only IDs cross the API: the node resolves the owner's prepared file, never a client path.
     */
    fun expand(user: String, request: GenerationRequest, budget: Int): GenerationRequest {
        if (request.attachments.isEmpty()) return request
        val share = maxOf(256, budget / request.attachments.values.sumOf { it.size })
        val messages = request.messages.mapIndexed { index, message ->
            val ids = request.attachments[index] ?: return@mapIndexed message
            val metas = ids.map { id ->
                val meta = store.get(user, id) ?: throw IllegalArgumentException("Attachment not found.")
                val view = view(meta)
                require(view["usable"] == true) { "Attachment «${meta.name}» cannot be used: ${view["reason"] ?: "preparing."}" }
                meta
            }
            val inputs = metas.filter { it.kind == "image" }.mapNotNull { images.input(user, it.id) }
            val blocks = metas.filter { it.kind == "document" }.map { meta ->
                "$ATTACHMENT_ID_PREFIX${meta.id} (documents.read can read more prepared text)\n"+AttachmentContext.block(meta.name, meta.pages, AttachmentContext.select(store.prepared(user, meta.id).readText(), message.content, share))
            }
            val text = if (blocks.isEmpty()) message.content else blocks.joinToString("\n\n") + "\n\n" + message.content
            ChatMessage(message.role, text, images = inputs)
        }
        return request.copy(messages = messages, attachments = emptyMap())
    }
}
