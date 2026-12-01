package nodellm.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

fun main() {
    val bytes = "GGUFtest-payload".toByteArray()
    val shortReads = object : ByteArrayInputStream(bytes) {
        override fun read(buffer: ByteArray, offset: Int, count: Int) = super.read(buffer, offset, minOf(count, 1))
    }
    val result = ByteArrayOutputStream()
    check(ModelFiles.copyGguf(shortReads, result, bytes.size.toLong()) == bytes.size.toLong())
    check(result.toByteArray().contentEquals(bytes))
    check(runCatching { ModelFiles.copyGguf(ByteArrayInputStream(bytes), ByteArrayOutputStream(), 4) }.isFailure)
    check(runCatching { ModelFiles.copyGguf(ByteArrayInputStream(byteArrayOf(1, 2)), ByteArrayOutputStream(), 4) }.isFailure)
    check(runCatching { ModelFiles.copyGguf(ByteArrayInputStream("NOPE".toByteArray()), ByteArrayOutputStream(), 4) }.isFailure)
    println("Model file checks passed: partial reads, header validation, truncation, byte limits")
}
