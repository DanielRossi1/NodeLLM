package nodellm.android

import android.os.SystemClock
import nodellm.core.ChatMessage
import nodellm.core.FinishReason
import nodellm.core.GenerationParameters
import nodellm.core.ImageInput
import nodellm.core.ImageMarker
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Encode check run at load on the attached pair: a 64x64 image (red left half, blue right half, generated here, no file) goes through
 * the real image path (tokenize, encode, decode a few tokens). It passes when the path completes and produces tokens; the model's wording
 * is recorded but never judged, since a small model can misname colors without any fault of the encoder.
 */
internal object VisionSelfTest {
    private const val SIZE = 64
    class Result(val passed: Boolean, val message: String, val ms: Long, val answer: String, val imageTokens: Int)

    fun run(backend: NativeBackend): Result {
        val image = ImageInput("self-test", SIZE, SIZE) { png() }
        val start = SystemClock.elapsedRealtime(); val answer = StringBuilder()
        return try {
            val tokens = backend.vision.imageTokens(listOf(image))
            val message = ChatMessage("user", ImageMarker.prefix(1) + "Which colors do you see? Answer in a few words.", images = listOf(image))
            val outcome = backend.generate(backend.loadedModel?.id ?: error("Model unavailable"), listOf(message),
                GenerationParameters(maximumTokens = 12, temperature = 0.0, topP = 1.0), { false }) { answer.append(it) }
            val ok = outcome.reason in setOf(FinishReason.STOP, FinishReason.LENGTH) && (outcome.completionTokens ?: 0) > 0 && (outcome.promptTokens ?: 0) > tokens
            Result(ok, if (ok) "Encode and decode completed." else "The image turn ended with ${outcome.reason} and no tokens.", SystemClock.elapsedRealtime() - start, answer.toString().trim(), tokens)
        } catch (error: Exception) {
            Result(false, error.message ?: error.javaClass.simpleName, SystemClock.elapsedRealtime() - start, answer.toString().trim(), 0)
        }
    }

    /** Minimal RGB PNG (8-bit, no interlace) of the fixture. */
    internal fun png(): ByteArray {
        val raw = ByteArray((SIZE * 3 + 1) * SIZE)
        for (y in 0 until SIZE) for (x in 0 until SIZE) { val at = y * (SIZE * 3 + 1) + 1 + x * 3; if (x < SIZE / 2) raw[at] = -1 else raw[at + 2] = -1 }
        val deflater = Deflater().apply { setInput(raw); finish() }
        val packed = ByteArray(raw.size + 64).let { buffer -> buffer.copyOf(deflater.deflate(buffer)) }.also { deflater.end() }
        val out = ByteArrayOutputStream().apply { write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)) }
        fun chunk(type: String, data: ByteArray) {
            fun int(value: Int) = out.write(byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte()))
            int(data.size); val body = type.toByteArray() + data; out.write(body); int(CRC32().apply { update(body) }.value.toInt())
        }
        chunk("IHDR", ByteArrayOutputStream().apply { repeat(2) { write(byteArrayOf(0, 0, 0, SIZE.toByte())) }; write(byteArrayOf(8, 2, 0, 0, 0)) }.toByteArray())
        chunk("IDAT", packed); chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }
}
