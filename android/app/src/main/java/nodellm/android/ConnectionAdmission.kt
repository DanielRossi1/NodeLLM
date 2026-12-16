package nodellm.android

import java.net.Inet6Address
import java.net.InetAddress

/**
 * Counts open sockets (each holds a worker while it is served) per remote source. A source with sockets open may use
 * only the shared workers, so the reserved ones stay available to sources with no open connection. Remote sources with
 * no open connection stop one worker short, so loopback (the master UI) always has one. IPv6 sources are counted per /64.
 */
class ConnectionAdmission(private val perAddress: Int = ConnectionLimits.ADDRESS_WORKERS,
                          private val workers: Int = ConnectionLimits.WORKERS,
                          private val reserved: Int = ConnectionLimits.RESERVED_WORKERS,
                          private val loopbackWorkers: Int = ConnectionLimits.LOOPBACK_WORKERS) {
    private val open = HashMap<Any?, Int>()
    private var total = 0

    @Synchronized fun tryAcquire(address: InetAddress?): Boolean {
        val source = sourceOf(address)
        val count = open[source] ?: 0
        if (count >= perAddress) return false
        val limit = when {
            address?.isLoopbackAddress == true -> workers
            count == 0 -> workers - loopbackWorkers
            else -> workers - reserved
        }
        if (total >= limit) return false
        open[source] = count + 1
        total++
        return true
    }

    @Synchronized fun release(address: InetAddress?) {
        val source = sourceOf(address)
        val count = open[source] ?: return
        if (count <= 1) open.remove(source) else open[source] = count - 1
        total--
    }

    companion object {
        /** The key a source is counted under: a global IPv6 address counts with its /64, anything else with its exact address. */
        internal fun sourceOf(address: InetAddress?): Any? = when {
            address !is Inet6Address || address.isLoopbackAddress || isIpv4Mapped(address.address) -> address
            else -> address.address.copyOf(PREFIX_BYTES).toList()
        }
        private const val PREFIX_BYTES = 8
        private fun isIpv4Mapped(bytes: ByteArray) =
            (0 until 10).all { bytes[it] == 0.toByte() } && bytes[10] == 0xff.toByte() && bytes[11] == 0xff.toByte()
    }
}
