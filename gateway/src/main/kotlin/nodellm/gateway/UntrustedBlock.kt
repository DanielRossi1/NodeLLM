package nodellm.gateway

import java.security.SecureRandom

/**
 * Wraps untrusted text (attachments, project notes) in data markers. Text without "<<<" cannot contain a marker, so it
 * gets plain markers, which costs no tokens for random hex. Text that contains "<<<" gets a fresh random token from
 * SecureRandom, so it cannot know the closing marker and cannot end the block early.
 */
internal object UntrustedBlock {
    private val random = SecureRandom()

    fun token(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    fun wrap(text: String): String {
        val token = if (text.contains("<<<")) token() else null
        val suffix = token?.let { "-$it" } ?: ""
        return "<<<BEGIN-DATA$suffix>>>\n$text\n<<<END-DATA$suffix>>>"
    }
}
