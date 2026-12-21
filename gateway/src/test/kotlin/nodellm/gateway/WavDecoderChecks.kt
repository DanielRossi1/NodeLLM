package nodellm.gateway

/** Malformed WAV input must surface as IllegalArgumentException (AudioRejected), never as an arithmetic or array fault. */
private fun decodeOutcome(bytes: ByteArray): Throwable? = runCatching { WavDecoder.decode(bytes) }.exceptionOrNull()

private fun streamingDataSize() {
    // RIFF size and data size 0xFFFFFFFF, as streaming writers emit before the length is known.
    val streamed = wavBytes(listOf(0.1f, 0.2f, 0.3f), dataSize = -1)
    val decoded = WavDecoder.decode(streamed)
    check(decoded.samples.size == 3 && decoded.sampleRate == 16_000) { "data claiming 0xFFFFFFFF decodes the available frames" }
}

private fun oversizedListChunk() {
    val header = wavBytes(listOf(0.5f))
    // Insert a LIST chunk with size 0xFFFFFFFF before the data chunk: it must be refused, not overflow.
    val fmtEnd = 12 + 8 + 16
    val list = "LIST".toByteArray() + byteArrayOf(-1, -1, -1, -1) + "INFOabc".toByteArray()
    val bytes = header.copyOfRange(0, fmtEnd) + list + header.copyOfRange(fmtEnd, header.size)
    val failure = decodeOutcome(bytes)
    check(failure is AudioRejected) { "a LIST chunk of 0xFFFFFFFF bytes is refused as AudioRejected, got $failure" }
}

private fun truncatedAndMutatedHeaders() {
    val valid = wavBytes(listOf(0.1f, -0.2f, 0.3f, 0.4f), channels = 2, rate = 48_000)
    for (length in 0..valid.size) {
        val failure = decodeOutcome(valid.copyOf(length))
        check(failure == null || failure is IllegalArgumentException) { "truncation to $length bytes gave ${failure?.javaClass?.name}" }
    }
    val random = java.util.Random(20261217L)
    repeat(4_000) {
        val mutated = valid.copyOf()
        repeat(1 + random.nextInt(3)) { mutated[random.nextInt(minOf(mutated.size, 48))] = random.nextInt(256).toByte() }
        val start = random.nextInt(mutated.size + 1)
        val end = start + random.nextInt(mutated.size - start + 1)
        val failure = runCatching { WavDecoder.decode(mutated, start, end) }.exceptionOrNull()
        check(failure == null || failure is IllegalArgumentException) { "mutation $it gave ${failure?.javaClass?.name}: ${failure?.message}" }
    }
}

fun main() {
    streamingDataSize()
    oversizedListChunk()
    truncatedAndMutatedHeaders()
    println("WavDecoderChecks passed")
}
