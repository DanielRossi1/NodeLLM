package nodellm.android

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/** Receives native token bytes and emits decoded text; a UTF-8 sequence split across chunks waits for its tail. */
internal class TokenSink(private val cancelled: () -> Boolean, private val output: (String) -> Unit, private val ready: () -> Unit = {}) {
    private val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
    private var pending = byteArrayOf()
    fun isCancelled(): Boolean = cancelled()
    fun onContextReady() { ready() }
    fun onChunk(bytes: ByteArray) { decode(bytes, false) }
    fun finish() { decode(byteArrayOf(), true) }
    private fun decode(bytes: ByteArray, end: Boolean) {
        val input = ByteBuffer.wrap(pending + bytes)
        val chars = CharBuffer.allocate(input.remaining() + 2)
        decoder.decode(input, chars, end)
        pending = ByteArray(input.remaining()).also { input.get(it) }
        if (end) decoder.flush(chars)
        chars.flip()
        if (chars.hasRemaining()) output(chars.toString())
    }
}
