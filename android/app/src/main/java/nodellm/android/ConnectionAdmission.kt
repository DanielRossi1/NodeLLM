package nodellm.android

import java.net.InetAddress

/**
 * Counts open sockets (each holds a worker while it is served) per remote address. An address with sockets open may
 * use only the shared workers, so the reserved ones stay available to addresses with no open connection.
 */
class ConnectionAdmission(private val perAddress: Int = ConnectionLimits.ADDRESS_WORKERS,
                          private val workers: Int = ConnectionLimits.WORKERS,
                          private val reserved: Int = ConnectionLimits.RESERVED_WORKERS) {
    private val open = HashMap<InetAddress?, Int>()
    private var total = 0

    @Synchronized fun tryAcquire(address: InetAddress?): Boolean {
        val count = open[address] ?: 0
        if (count >= perAddress) return false
        val limit = if (count == 0) workers else workers - reserved
        if (total >= limit) return false
        open[address] = count + 1
        total++
        return true
    }

    @Synchronized fun release(address: InetAddress?) {
        val count = open[address] ?: return
        if (count <= 1) open.remove(address) else open[address] = count - 1
        total--
    }
}
