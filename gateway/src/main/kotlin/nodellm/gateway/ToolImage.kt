package nodellm.gateway

import java.util.Base64

/**
 * A picture a tool produced, validated at construction: a PNG, JPEG or WebP whose first bytes match the declared [mime], within
 * [MAXIMUM_BYTES]. It is data for the user and, when the loaded model can see images, for the model; it is never a permission.
 * Build one with [of] or [fromBase64]; both throw IllegalArgumentException with the reason, which tools report as a failed call.
 */
class ToolImage private constructor(val bytes: ByteArray, val mime: String) {
    override fun toString() = "ToolImage($mime ${bytes.size} bytes)"

    companion object {
        const val MAXIMUM_BYTES = 4 shl 20
        /** At most this many pictures of one result are kept; the rest are named as omitted. */
        const val MAXIMUM_PER_RESULT = 4
        /** Base64 characters of one picture at [MAXIMUM_BYTES]: 4 characters per 3 bytes, rounded up. */
        const val MAXIMUM_BASE64_CHARACTERS = (MAXIMUM_BYTES + 2) / 3 * 4
        val MIMES = setOf("image/jpeg", "image/png", "image/webp")

        fun of(bytes: ByteArray, mime: String): ToolImage {
            val declared = mime.trim().lowercase()
            require(declared in MIMES) { "Unsupported image type: use image/jpeg, image/png or image/webp." }
            require(bytes.isNotEmpty() && bytes.size <= MAXIMUM_BYTES) { "An image is 1 byte to ${MAXIMUM_BYTES shr 20} MiB." }
            require(AttachmentSniffer.imageMime(bytes) == declared) { "The image bytes are not $declared." }
            return ToolImage(bytes, declared)
        }

        /** [base64] is length-checked before it is decoded, so an oversized payload never allocates its bytes. */
        fun fromBase64(base64: String, mime: String): ToolImage {
            require(base64.length <= MAXIMUM_BASE64_CHARACTERS) { "An image is 1 byte to ${MAXIMUM_BYTES shr 20} MiB." }
            val bytes = try { Base64.getDecoder().decode(base64) } catch (_: IllegalArgumentException) { throw IllegalArgumentException("The image data is not valid base64.") }
            return of(bytes, mime)
        }
    }
}

/**
 * What a built-in tool returns when it produces pictures: the [text] the model reads and the [images] kept for the caller.
 * Return it from a handler created with [BuiltinTool.withImages]; the node stores the images in the calling user's own store.
 */
class ToolOutput(val text: String, val images: List<ToolImage> = emptyList())
