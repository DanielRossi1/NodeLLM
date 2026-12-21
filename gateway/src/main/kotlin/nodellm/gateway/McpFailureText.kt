package nodellm.gateway

import java.io.IOException
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * The one line the master sees as the last error of an MCP server. The texts are fixed here: a token, the URL, a header
 * or a server reply is never copied into them, and the length is capped.
 */
internal object McpFailureText {
    const val MAX_LENGTH = 300
    private const val GENERIC = "The MCP server could not be reached."

    fun describe(error: Throwable, trust: TlsTrust, network: NetworkFailureClassifier = NetworkFailureClassifier.NONE): String {
        val causes = generateSequence(error) { cause -> cause.cause?.takeIf { it !== cause } }.toList()
        val text = if (causes.any { it is SSLException || it is CertificateException }) tls(causes, trust) else plain(error, causes, network)
        return text.take(MAX_LENGTH)
    }

    /** The protocol messages of the MCP client are already safe; network failures are named by their type, never by their text. */
    private fun plain(error: Throwable, causes: List<Throwable>, network: NetworkFailureClassifier): String {
        val message = error.message.orEmpty()
        causes.firstOrNull { it is McpSafeFailure }?.let { return it.message.orEmpty() }
        val kinds = causes.mapNotNull { cause -> kindOf(cause) ?: network.classify(cause) }.toSet()
        return when {
            message.startsWith("The MCP server") || message.startsWith("MCP server") -> message.take(MAX_LENGTH)
            message.startsWith("MCP reply exceeds") -> "The MCP server's reply was larger than this node accepts."
            // The server's own error text is data from outside: its code is not used and its words are never copied.
            message.startsWith("MCP error:") -> "The MCP server reported an error for this request."
            NetworkFailureKind.UNRESOLVED_HOST in kinds -> "The host name could not be resolved."
            NetworkFailureKind.CONNECTION_REFUSED in kinds -> "The connection was refused."
            NetworkFailureKind.SEND_TIMEOUT in kinds -> "The server stopped accepting the request. Check that it is running and reads its input, then try again."
            NetworkFailureKind.TIMEOUT in kinds -> "The server did not answer in time."
            else -> GENERIC
        }
    }

    /** The failures the gateway raises itself; the platform's own exception types are classified by the adapter. */
    private fun kindOf(cause: Throwable): NetworkFailureKind? = when (cause) {
        is HostLookupTimeout -> NetworkFailureKind.UNRESOLVED_HOST
        is McpHeadTimeout -> NetworkFailureKind.TIMEOUT
        is McpSendTimeout -> NetworkFailureKind.SEND_TIMEOUT
        is McpCallTimeout -> NetworkFailureKind.TIMEOUT
        else -> null
    }

    /** The JDK and combined trust manager words for a certificate that names another host. */
    private fun namesOtherHost(message: String): Boolean =
        message.contains("does not name this host", ignoreCase = true) || message.contains("subject alternative name", ignoreCase = true) ||
            message.contains("name matching", ignoreCase = true)

    private fun tls(causes: List<Throwable>, trust: TlsTrust): String {
        val pinned = trust.mode == TrustMode.PINNED
        val validity = causes.any { it is CertificateExpiredException || it is CertificateNotYetValidException } ||
            causes.any { it.message?.contains("validity dates") == true }
        return when {
            validity && pinned -> "The server's pinned certificate is outside its validity dates. Check it and pin it again."
            causes.any { it is CertificateExpiredException } -> "The server's certificate has expired. Renew it, or pin the new certificate."
            causes.any { it is CertificateNotYetValidException } -> "The server's certificate is not valid yet. Check the server's clock and the certificate dates."
            pinned && causes.any { it is CertificateException } -> "The server's certificate changed since it was pinned. Check it and pin it again."
            causes.any { cause -> cause is SSLPeerUnverifiedException || cause.message.orEmpty().let(::namesOtherHost) } ->
                "The server's certificate does not name this address. Use the host name or IP address on the certificate."
            trust.mode == TrustMode.SYSTEM && causes.any { it is CertificateException } ->
                "The server's certificate is not trusted. If it is signed by a CA installed on this phone, set Certificate trust to " +
                    "'Certificates installed on this phone', or pin the certificate."
            trust.mode == TrustMode.USER_CA && causes.any { it is CertificateException } ->
                "The server's certificate is not trusted, even with the certificates installed on this phone. Check its CA, or pin the certificate."
            else -> "The TLS connection to the server failed (${causes.first().javaClass.simpleName})."
        }
    }
}

/** A failure whose message is fixed text written in this code, safe to show to the master as it is. */
internal open class McpSafeFailure(message: String) : IOException(message)

/** One MCP call used up its overall time, counting every stage of it. */
internal class McpCallTimeout(message: String) : IOException(message)

/** The caller cancelled the call, and its connection was closed. */
internal class McpCallCancelled : McpSafeFailure("The MCP call was cancelled.")
