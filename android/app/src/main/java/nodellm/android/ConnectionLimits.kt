package nodellm.android

/** Transport limits for the HTTPS listener. The phone master uses the native channel and is not affected. */
object ConnectionLimits {
    /** Overall budget for reading one request (line, headers and body), counted from its first read. */
    const val REQUEST_READ_MILLIS = 10_000L
    /** Worker threads serving connections; a streamed response keeps its worker until the stream ends. */
    const val WORKERS = 8
    /** Workers kept for remote addresses with no open connection; an address already holding one cannot take them. */
    const val RESERVED_WORKERS = 2
    /** Workers only loopback may take: remote addresses with no open connection stop one short of the workers. */
    const val LOOPBACK_WORKERS = 1
    /** Concurrent sockets per remote address, applied before any authentication. Browsers open up to six per host. */
    const val CONNECTIONS_PER_ADDRESS = 6
    /** Workers one address can hold at most: the socket cap, never more than the workers outside the reservation. */
    val ADDRESS_WORKERS = minOf(CONNECTIONS_PER_ADDRESS, WORKERS - RESERVED_WORKERS)
    init {
        require(ADDRESS_WORKERS + RESERVED_WORKERS <= WORKERS) { "One address must leave workers for others" }
        require(LOOPBACK_WORKERS in 1 until WORKERS) { "Loopback needs a worker that remote addresses cannot take" }
    }
    /** Most declared body bytes an early reply reads before closing; the rest of a larger body is left unread. */
    const val UNREAD_DRAIN_BYTES = 64 * 1024
    /** Requests served on one keep-alive connection before the server closes it. */
    const val REQUESTS_PER_CONNECTION = 16
    /** Keep-alive idle limit: the socket read timeout passed to NanoHTTPD by NodeService. */
    const val IDLE_READ_MILLIS = 5_000
}
