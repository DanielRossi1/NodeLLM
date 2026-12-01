package nodellm.gateway

import java.nio.ByteBuffer

/** Route-level nesting guard for request bodies; syntax problems are left to the parser that reports them. */
object JsonDepth {
    const val MAXIMUM = 64

    /** Throws JsonTooDeep when [body] nests deeper than [maximum] in strict JSON; other input is not judged here. */
    fun enforce(body: ByteArray, maximum: Int = MAXIMUM) {
        val text = runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString() }.getOrNull() ?: return
        try { StrictJson.walk(text, maximum) } catch (error: IllegalArgumentException) { if (error is JsonTooDeep) throw error }
    }
}
