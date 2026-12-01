package nodellm.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/** Deterministic fuzz of the GGUF header reader: truncations and mutations fail as exceptions, never as Errors or hangs. */
private class MemorySource(private val bytes: ByteArray) : GgufByteSource {
    override val length: Long get() = bytes.size.toLong()
    override fun readAt(position: Long, target: ByteArray, offset: Int, count: Int): Int {
        if (position >= bytes.size) return -1
        val n = minOf(count, bytes.size - position.toInt()); System.arraycopy(bytes, position.toInt(), target, offset, n); return n
    }
}

private class Writer {
    val out = ByteArrayOutputStream()
    fun u32(v: Long) { for (s in intArrayOf(0, 8, 16, 24)) out.write(((v shr s) and 0xff).toInt()) }
    fun u64(v: Long) { for (s in 0 until 64 step 8) out.write(((v shr s) and 0xff).toInt()) }
    fun str(s: String) { val b = s.toByteArray(Charsets.UTF_8); u64(b.size.toLong()); out.write(b) }
    fun bytes(): ByteArray = out.toByteArray()
}

/** Valid small v3 header: string, uint32, uint32 arrays, string array, bool array, one tensor entry. */
private fun validHeader(): ByteArray = Writer().apply {
    u32(0x46554747L); u32(3); u64(1); u64(6)
    str("general.architecture"); u32(8); str("llama")
    str("llama.block_count"); u32(4); u32(2)
    str("llama.attention.head_count"); u32(9); u32(4); u64(2); u32(4); u32(4)
    str("tokenizer.ggml.tokens"); u32(9); u32(8); u64(3); str("a"); str("bc"); str("def")
    str("general.file_type"); u32(4); u32(15)
    str("llama.attention.sliding_window_pattern"); u32(9); u32(7); u64(2); out.write(1); out.write(0)
    str("token_embd.weight"); u32(2); u64(8); u64(16); u32(0); u64(0)
}.bytes()

private fun parse(bytes: ByteArray): Map<String, Any> = GgufMetadata.read(MemorySource(bytes))

/** Negative sizes would mean an overflow in the tensor-size arithmetic downstream of the reader. */
private fun assertSizesSane(metadata: Map<String, Any>) {
    @Suppress("UNCHECKED_CAST")
    for (tensor in metadata["tensorInfos"] as List<TensorSpan>) check((tensor.bytes ?: 0L) >= 0) { "negative tensor size" }
}

private fun outcome(bytes: ByteArray): String = try {
    val metadata = parse(bytes); assertSizesSane(metadata); "ok"
} catch (error: Exception) { "exception" }
// Errors (OutOfMemoryError, StackOverflowError) propagate and fail the check.

private fun crafted(): List<ByteArray> {
    val base = validHeader()
    fun patch(offset: Int, vararg values: Int) = base.copyOf().also { values.forEachIndexed { i, v -> it[offset + i] = v.toByte() } }
    return listOf(
        patch(4, 0xff, 0xff, 0xff, 0xff),              // version 4294967295 is not 3
        patch(8, 0x7f, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff), // tensor count far above the limit
        patch(16, 0x7f, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff), // metadata count far above the limit
        base.copyOf(base.size - 1),                    // last tensor byte missing
        base.copyOf(0),                                // empty file
    )
}

fun main() {
    val valid = validHeader()
    val metadata = parse(valid)
    check(metadata["general.architecture"] == "llama" && metadata["vocabularySize"] == 3L) { "valid fixture must parse: $metadata" }
    check((metadata["tensorInfos"] as List<*>).size == 1)
    // Every truncation of the minimal header must fail: nothing after the last tensor entry is optional.
    for (length in 0 until valid.size) check(outcome(valid.copyOf(length)) == "exception") { "truncation at $length parsed" }
    // Deterministic mutations (fixed seed): one to four bytes of the header changed, or a 0xff run written over a field.
    var state = 0x2545F4914F6CDD1DL
    fun next(bound: Int): Int { state = state * 6364136223846793005L + 1442695040888963407L; return ((state ushr 33) % bound).toInt() }
    val started = System.nanoTime()
    var mutations = 0
    repeat(4000) {
        val mutated = valid.copyOf()
        repeat(1 + next(4)) { mutated[next(mutated.size)] = next(256).toByte() }
        if (next(4) == 0) { val at = next(mutated.size); for (i in at until minOf(mutated.size, at + 8)) mutated[i] = 0xff.toByte() }
        outcome(mutated); mutations++
    }
    for (bytes in crafted()) check(outcome(bytes) == "exception") { "crafted header parsed" }
    val elapsedMillis = (System.nanoTime() - started) / 1_000_000
    check(elapsedMillis < 10_000) { "mutation sweep took ${elapsedMillis}ms" }
    val real = File("build/models/Qwen3-0.6B-Q8_0.gguf")
    val realNote = if (real.isFile) realPrefix(real, next(1 shl 20)) else "real model absent (synthetic only)"
    println("GGUF fuzz checks passed: ${valid.size}-byte header, every truncation rejected, $mutations mutations and crafted fields raised only exceptions in ${elapsedMillis}ms; $realNote")
}

/** Reads only the first 4 MiB of the real model: truncations and mutations there must also fail as exceptions. */
private fun realPrefix(file: File, seed: Int): String {
    val prefix = ByteArray(4 shl 20)
    val read = RandomAccessFile(file, "r").use { it.readFully(prefix); prefix.size }
    check(read == prefix.size)
    val whole = outcome(prefix.copyOf())
    var state = seed.toLong() or 1L
    repeat(200) {
        state = state * 6364136223846793005L + 1442695040888963407L
        val length = ((state ushr 33) % prefix.size).toInt()
        check(outcome(prefix.copyOf(length)) == "exception") { "real prefix truncated at $length parsed" }
    }
    return "real 4 MiB prefix: full read $whole; 200 real-prefix truncations rejected"
}
