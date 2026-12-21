package nodellm.android

import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import nodellm.core.GgufByteSource
import nodellm.core.ModelDescriptor

/**
 * Reads a remote GGUF header in one forward pass. The parser pulls 1 MiB Range blocks as it reaches them; while a block is
 * consumed, up to [PARALLEL] - 1 following blocks are requested in parallel (read-ahead), so a large tokenizer costs fewer
 * round trips. Bounded by [TIMEOUT_NANOS] overall. A pinned header is unverified until the full file passes SHA-256 at download
 * completion. A successful read is kept per pinned URL, SHA-256 and length: the same file is never read again in this session.
 */
class HubModelHeader(private val http: HubHttp, private val clock: () -> Long = System::nanoTime,
                     private val cache: MutableMap<String, ModelDescriptor> = sharedCache) {
    fun inspect(variant: HubVariant): ModelDescriptor {
        val key = "${variant.url()}|${variant.sha256}|${variant.bytes}"
        synchronized(cache) { cache[key] }?.let { return it }
        val source = RemoteGgufSource(http, variant, clock)
        val descriptor = try { ModelDescriptor.describe(source, variant.path) } finally { source.close() }
            .copy(bytes = variant.bytes, metadataSource = "Remote GGUF at a pinned revision; SHA-256 not yet verified")
        synchronized(cache) { cache[key] = descriptor }
        return descriptor
    }

    /** Forward-reading source: the parser's block, plus read-ahead blocks in flight on a small daemon pool. */
    private class RemoteGgufSource(private val http: HubHttp, private val variant: HubVariant, private val clock: () -> Long) : GgufByteSource {
        private val deadline = clock() + TIMEOUT_NANOS
        private val pool = Executors.newFixedThreadPool(PARALLEL) { Thread(it, "hub-header-read").apply { isDaemon = true } }
        /** Requests by block index. Only the parser thread touches this map; the futures run on [pool]. */
        private val requests = HashMap<Long, Future<ByteArray>>()
        private var current = -1L
        private var block = ByteArray(0)
        override val length: Long = variant.bytes

        override fun readAt(position: Long, target: ByteArray, offset: Int, count: Int): Int {
            if (position >= length) return -1
            if (position >= MAX_HEADER) throw IOException("GGUF header is larger than ${MAX_HEADER shr 20} MiB; the estimate is not available for this file")
            val wanted = position / BLOCK
            if (wanted != current) { block = await(wanted); current = wanted }
            val start = (position - wanted * BLOCK).toInt()
            val copied = minOf(count, block.size - start)
            block.copyInto(target, offset, start, start + copied)
            return copied
        }

        fun close() { pool.shutdownNow() }

        /** Waits for [index] within the budget and starts the blocks after it; requests behind the parser are cancelled. */
        private fun await(index: Long): ByteArray {
            val future = requests.remove(index) ?: submit(index)
            requests.keys.filter { it < index }.forEach { requests.remove(it)?.cancel(true) }
            for (ahead in 1 until PARALLEL) {
                val next = index + ahead
                if (next * BLOCK < minOf(length, MAX_HEADER)) requests.getOrPut(next) { submit(next) }
            }
            val remaining = deadline - clock()
            check(remaining > 0) { TIMEOUT_MESSAGE }
            return try { future.get(remaining, TimeUnit.NANOSECONDS) }
            catch (failure: ExecutionException) { throw failure.cause ?: failure }
            catch (timeout: TimeoutException) { throw IllegalStateException(TIMEOUT_MESSAGE, timeout) }
        }

        private fun submit(index: Long): Future<ByteArray> =
            pool.submit(Callable { fetch(index * BLOCK, minOf(BLOCK, length - index * BLOCK)) })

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
        /** Header blocks in flight at once, the parser's own block included; bounded so a phone's network is not flooded. */
        const val PARALLEL = 3
        const val TIMEOUT_MESSAGE = "Reading the GGUF header timed out after 30 seconds. Retry the RAM estimate; the download is not affected."
        private const val CACHED_HEADERS = 32
        /** Successful header reads of this session, most recently used last. */
        private val sharedCache = object : LinkedHashMap<String, ModelDescriptor>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ModelDescriptor>?) = size > CACHED_HEADERS
        }
    }
}
