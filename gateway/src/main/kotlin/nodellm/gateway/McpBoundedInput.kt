package nodellm.gateway

import java.io.FilterInputStream
import java.io.InputStream

/**
 * The only place the MCP reply limits are enforced: at most [MAX_BYTES] are read from [input] in total, and no read
 * completes after [deadlineNanos]. An endless line therefore fails at 1 MiB instead of growing in memory.
 */
internal class McpBoundedInput(input: InputStream, private val deadlineNanos: Long = Long.MAX_VALUE) : FilterInputStream(input) {
    private var left = MAX_BYTES.toLong()

    override fun read(): Int = super.read().also { if (it >= 0) spend(1) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) spend(it) }

    private fun spend(bytes: Int) {
        left -= bytes
        check(left >= 0) { "MCP reply exceeds 1 MiB" }
        check(System.nanoTime() <= deadlineNanos) { "MCP reply timed out" }
    }

    companion object {
        const val MAX_BYTES = 1 shl 20
    }
}
