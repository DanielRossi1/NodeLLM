package nodellm.gateway

data class AttachmentLimits(val fileBytes: Long = 16L shl 20, val userBytes: Long = 64L shl 20, val userFiles: Int = 64,
                            val chunkBytes: Int = AttachmentRoutes.RAW_CHUNK_BYTES, val characters: Int = 400_000, val pages: Int = 200,
                            /** An upload or preparation still in its state after this time is deleted and stops counting. */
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
