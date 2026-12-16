package nodellm.gateway

import java.net.InetAddress

/**
 * The one public-address rule for outbound HTTPS: web fetches, browser egress and Hugging Face downloads all use it.
 * Excludes private, loopback, link-local, unique-local, CGNAT, multicast and documentation/benchmark ranges.
 */
object PublicAddress {
    fun isPublic(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress || address.isMulticastAddress) return false
        val b = address.address.map { it.toInt() and 255 }
        return if (b.size == 4) !(b[0] == 0 || b[0] >= 224 || b[0] == 100 && b[1] in 64..127 || b[0] == 192 && b[1] == 0 || b[0] == 198 && b[1] in 18..19 || b[0] == 198 && b[1] == 51 && b[2] == 100 || b[0] == 203 && b[1] == 0 && b[2] == 113)
        else (b[0] and 0xe0) == 0x20 && !(b[0] == 0x20 && (b[1] == 2 || b[1] == 1 && (b[2] == 0 && b[3] < 32 || b[2] == 13 && b[3] == 184)))
    }

    /** For callers that have already seen an IP literal (colon or dotted digits): true when it is public; anything unparsable is false. */
    fun isPublicLiteral(host: String): Boolean = runCatching { isPublic(InetAddress.getByName(host)) }.getOrDefault(false)
}
