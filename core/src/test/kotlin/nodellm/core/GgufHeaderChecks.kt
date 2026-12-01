package nodellm.core

import java.io.DataInputStream
import java.io.RandomAccessFile
import java.nio.file.Files

fun main() {
    val file = Files.createTempFile("gguf-buffer", ".bin").toFile()
    try {
        val content = ByteArray(150_007) { ((it * 73 + 91) and 255).toByte() }
        file.writeBytes(content)
        var reads = 0
        val source = object : RandomAccessFile(file, "r") {
            override fun read(bytes: ByteArray): Int { reads++; return super.read(bytes) }
        }
        source.use {
            val input = GgufHeaderInput(it)
            DataInputStream(content.inputStream()).use { expected ->
                repeat(18_750) { check(input.readLong() == expected.readLong()) }
                repeat(7) { check(input.readUnsignedByte() == expected.readUnsignedByte()) }
            }
            check(reads == 3) { "Primitive reads must share bounded blocks, not perform per-byte file IO" }
            check(runCatching { input.readByte() }.isFailure)
            input.seek(65_530)
            val crossBoundary = ByteArray(70_000).also(input::readFully)
            check(crossBoundary.contentEquals(content.copyOfRange(65_530, 135_530)))
            input.seek(content.size - 2L)
            check(runCatching { input.readInt() }.isFailure)
        }
    } finally { file.delete() }
    println("GGUF header buffer checks passed: exact primitives, block IO, seeks, boundaries and truncation")
}
