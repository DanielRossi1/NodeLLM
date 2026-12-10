package nodellm.core

/**
 * A prepared image of a user turn: a normalized PNG that the node itself resolved from the owner's attachment store.
 * It is built only by the node (never from a client path or URL) and is data for the model, never a permission.
 * [load] reads the bytes when the turn is generated, so a queued request holds no pixels; it is transient, so a stored journal
 * keeps only id and size and the node re-attaches the owner's prepared file by id.
 */
class ImageInput(val id: String, val width: Int, val height: Int, @Transient private val load: () -> ByteArray) {
    init { require(id.isNotBlank() && width > 0 && height > 0) }
    fun png(): ByteArray = load()
    override fun toString() = "ImageInput($id ${width}x$height)"
}

/** The one marker the native prompt builder replaces with the tokens of the next image (native/image-parts.hpp). */
object ImageMarker {
    const val CHARACTER = ''
    const val MAXIMUM_PER_MESSAGE = 8

    /** Text of [messages] must never carry the marker of its own: removed everywhere when the request has images. */
    fun strip(text: String): String = if (CHARACTER in text) text.replace(CHARACTER.toString(), "") else text
    fun prefix(count: Int): String = CHARACTER.toString().repeat(count)
}
