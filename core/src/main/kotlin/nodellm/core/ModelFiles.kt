package nodellm.core

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream

object ModelFiles {
    fun copyGguf(input: InputStream, output: OutputStream, maximumBytes: Long): Long {
        require(maximumBytes >= 4)
        val magic = ByteArray(4)
        DataInputStream(input).readFully(magic)
        require(magic.contentEquals("GGUF".toByteArray(Charsets.US_ASCII))) { "A GGUF model file is required" }
        output.write(magic)
        val buffer = ByteArray(64 * 1024)
        var total = 4L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return total
            if (count == 0) continue
            total = Math.addExact(total, count.toLong())
            require(total <= maximumBytes) { ModelSizeLimit.exceeded(maximumBytes) }
            output.write(buffer, 0, count)
        }
    }
}
