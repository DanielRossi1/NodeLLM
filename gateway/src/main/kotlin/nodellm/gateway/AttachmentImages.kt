package nodellm.gateway

import nodellm.core.ChatMessage
import nodellm.core.ImageInput
import java.util.Base64

/**
 * The prepared images of one owner: typed model input and the owner-only preview. Only READY images are served, by ID within the
 * caller's own store; [unavailable] is the runtime's reason for refusing images (null when it accepts them).
 */
class AttachmentImages(private val store: AttachmentStore, private val unavailable: () -> String?) {
    private fun ready(user: String, id: String) = runCatching { store.get(user, id) }.getOrNull()
        ?.takeIf { it.kind == "image" && it.state == "READY" && (it.width ?: 0) > 0 && (it.height ?: 0) > 0 }

    /** The typed input of image [id], or null when it is not a READY image of [user]. Bytes are read when the turn is generated. */
    fun input(user: String, id: String): ImageInput? = ready(user, id)?.let { meta ->
        ImageInput(meta.id, meta.width!!, meta.height!!) { store.preparedImage(user, meta.id).readBytes() }
    }

    /** Earlier turns of a rebuilt conversation keep their images, but only while the runtime accepts images and the owner still has them. */
    fun restore(user: String, message: ChatMessage, ids: List<String>): ChatMessage {
        if (message.role != "user" || unavailable() != null) return message.copy(images = emptyList())
        val images = ids.mapNotNull { input(user, it) }
        return if (images.isEmpty()) message else message.copy(images = images)
    }

    /** Turns that already carry images (a live run) lose them when the loaded model cannot take images any more. */
    fun usable(message: ChatMessage): ChatMessage = if (message.images.isEmpty() || unavailable() == null) message else message.copy(images = emptyList())

    /** The prepared PNG as JSON for a preview; the same bytes the model sees. */
    fun preview(user: String, id: String): Map<String, Any?>? = ready(user, id)?.let { meta ->
        mapOf("id" to meta.id, "mime" to "image/png", "width" to meta.width, "height" to meta.height,
            "base64" to Base64.getEncoder().encodeToString(store.preparedImage(user, meta.id).readBytes()))
    }
}
