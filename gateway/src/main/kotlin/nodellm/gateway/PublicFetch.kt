package nodellm.gateway

/**
 * Port for outbound public HTTPS reads. Tools depend on this interface with plain types only: no sockets, no java.net.
 * The real adapter is [PublicHttps]; host checks substitute an in-memory fake.
 * Refused requests throw IllegalArgumentException; cancellation and timeouts throw IllegalStateException; transport
 * failures throw java.io.IOException subtypes from the adapter.
 */
interface PublicFetch {
    fun get(request: PublicFetchRequest): PublicFetchResponse

    fun get(url: String, cancelled: () -> Boolean = { false }, follow: Boolean = true, headers: Map<String, String> = emptyMap()): PublicFetchResponse =
        get(PublicFetchRequest(url, cancelled, follow, headers))
}

/** With [follow] false a redirect is returned as is, so a caller that owns the page address can navigate each hop itself. */
class PublicFetchRequest(
    val url: String,
    val cancelled: () -> Boolean = { false },
    val follow: Boolean = true,
    val headers: Map<String, String> = emptyMap(),
)

/** A bounded answer: [body] is never larger than the adapter's byte limit. */
data class PublicFetchResponse(val url: String, val status: Int, val headers: Map<String, String>, val body: ByteArray)
