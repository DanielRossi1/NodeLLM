package nodellm.android

import java.io.IOException
import nodellm.core.GgufByteSource
import nodellm.core.ModelDescriptor

/**
 * Reads a remote GGUF header in one forward pass. The parser pulls 1 MiB Range blocks only when it reaches them, so the
 * download is the header itself, once, instead of a re-read from byte zero at each size step. Bounded by [TIMEOUT_NANOS]
 * overall. A pinned header is unverified until the full file passes SHA-256 at download completion.
 */
class HubModelHeader(private val http: HubHttp, private val clock: () -> Long = System::nanoTime) {
    fun inspect(variant: HubVariant): ModelDescriptor {
        val descriptor = ModelDescriptor.inspect(RemoteGgufSource(http, variant, clock))
        return descriptor.copy(bytes = variant.bytes, metadataSource = "Remote GGUF at a pinned revision; SHA-256 not yet verified")
    }

    /** Forward-reading source: keeps one block in memory and fetches the next block when the parser needs it. */
    private class RemoteGgufSource(private val http: HubHttp, private val variant: HubVariant, private val clock: () -> Long) : GgufByteSource {
        private val deadline = clock() + TIMEOUT_NANOS
        private var index = -1L
        private var block = ByteArray(0)
        override val length: Long = variant.bytes

        override fun readAt(position: Long, target: ByteArray, offset: Int, count: Int): Int {
            if (position >= length) return -1
            if (position >= MAX_HEADER) throw IOException("GGUF header is larger than ${MAX_HEADER shr 20} MiB; the estimate is not available for this file")
            val wanted = position / BLOCK
            if (wanted != index) { block = fetch(wanted * BLOCK, minOf(BLOCK, length - wanted * BLOCK)); index = wanted }
            val start = (position - wanted * BLOCK).toInt()
            val copied = minOf(count, block.size - start)
            block.copyInto(target, offset, start, start + copied)
            return copied
        }

        private fun fetch(from: Long, size: Long): ByteArray {
            check(clock() < deadline) { TIMEOUT_MESSAGE }
            val last = from + size - 1
            val connection = http.open(variant.url(), from, last)
            try {
                val code = connection.responseCode
                check(code in setOf(200, 206)) { HubHttp.diagnostic(code) }
                // 206 must start exactly at the requested block; a plain 200 is only usable from the first byte.
                if (code == 206) {
                    val range = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(connection.getHeaderField("Content-Range") ?: "")
                    require(range != null && range.groupValues[1].toLong() == from && range.groupValues[3].toLong() == length &&
                        range.groupValues[2].toLong() >= last) { "Unexpected remote header range" }
                } else require(from == 0L) { "The remote server ignored the header range request" }
                val bytes = ByteArray(size.toInt())
                connection.inputStream.use { input ->
                    var filled = 0
                    while (filled < bytes.size) {
                        check(clock() < deadline) { TIMEOUT_MESSAGE }
                        val read = input.read(bytes, filled, bytes.size - filled)
                        check(read > 0) { "Remote header truncated" }
                        filled += read
                    }
                }
                return bytes
            } finally { connection.disconnect() }
        }
    }

    companion object {
        const val BLOCK = 1L shl 20
        const val MAX_HEADER = 32L shl 20
        const val TIMEOUT_NANOS = 30_000_000_000L
        const val TIMEOUT_MESSAGE = "Reading the GGUF header timed out after 30 seconds. Retry the RAM estimate; the download is not affected."
    }
}
