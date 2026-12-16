package nodellm.android

/**
 * Pure formatting and redaction for WebView diagnostics. It has no Android types, so host checks compile it directly.
 * Log lines carry levels, file names, line numbers, asset paths and capped text with secrets removed; never chat content.
 */
object WebConsoleLog {
    const val TAG = "NodeLLM-web"
    const val MAX_MESSAGE_LENGTH = 300
    private val lineBreaks = Regex("""[\r\n]+""")

    /**
     * Ordered redaction table. Every pattern is a single bounded character class with no nested or overlapping
     * quantifiers, so matching is linear; the scheme lookbehind keeps the URL rule from restarting inside a word.
     */
    private val redactions: List<Pair<Regex, String>> = listOf(
        Regex("""(?<![A-Za-z0-9+.-])([A-Za-z][A-Za-z0-9+.-]*://[^\s?#]*)[?#]\S*""") to "$1",
        Regex("""://[^/@\s]+@""") to "://", // user:password@ in a URL
        Regex("""(?i)\bbearer\s+[A-Za-z0-9._~+/=-]+""") to "Bearer [redacted]",
        Regex("""(?i)\bbasic\s+[A-Za-z0-9+/=]{8,}""") to "Basic [redacted]",
        Regex("""(?i)\b(x-api-key|authorization)\s*:\s*\S+""") to "$1: [redacted]",
        // Quoted values run to the closing quote or the end of the line, so a value with spaces is fully removed.
        Regex("""(?i)((?:api[_-]?key|token|secret|password)["']?\s*[:=]\s*)(?:"[^"\r\n]*"?|'[^'\r\n]*'?)""") to "$1[redacted]",
        Regex("""(?i)(\bpassword["']?\s*[:=]\s*)[^\r\n]+""") to "$1[redacted]",
        Regex("""(?i)(["']?(?:api[_-]?key|token|secret|password)["']?\s*[:=]\s*["']?)[^\s"',}&]+""") to "$1[redacted]",
        Regex("""(?i)\b(key|api[_-]?key|token|secret|password)=[^\s&]*""") to "$1=[redacted]",
        Regex("""\b[0-9a-f-]{36}\.[A-Za-z0-9_-]{43}""") to "[redacted]", // node API key: UUID, dot, 43-character token
        Regex("""\bhf_[A-Za-z0-9]{20,}""") to "[redacted]",
        Regex("""\bgithub_pat_[A-Za-z0-9_]{20,}""") to "[redacted]",
        Regex("""\bxox[abprs]-[A-Za-z0-9-]{8,}""") to "[redacted]",
        Regex("""\bAIza[0-9A-Za-z_-]{20,}""") to "[redacted]",
        Regex("""-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----""") to "[redacted]",
        Regex("""\b(sk|pk|ghp)[-_][A-Za-z0-9_-]{8,}""") to "[redacted]",
    )

    /** Only warnings and errors (including uncaught errors, reported as ERROR) are logged; LOG, DEBUG and TIP may hold user content. */
    fun consoleLine(level: String, sourceId: String, line: Int, message: String): String? {
        if (level != "ERROR" && level != "WARNING") return null
        return "$level ${fileName(sourceId)}:$line ${text(message)}"
    }

    fun httpErrorLine(path: String, status: Int): String = "HTTP $status for ${text(assetPath(path))}"

    fun missingAssetLine(path: String): String = "Asset not served: ${text(assetPath(path))}"

    /** Removes the query string and fragment, so an asset is logged by path only. */
    fun assetPath(raw: String): String = raw.substringBefore('?').substringBefore('#')

    /** Redacts secrets, removes line breaks, then caps the length; redaction runs first so a cut cannot expose a token. */
    fun text(raw: String, maxLength: Int = MAX_MESSAGE_LENGTH): String {
        require(maxLength >= 4) { "maxLength must leave room for the ellipsis" }
        val clean = lineBreaks.replace(redact(raw), " ")
        return if (clean.length <= maxLength) clean else clean.take(maxLength - 3) + "..."
    }

    fun redact(raw: String): String = redactions.fold(raw) { text, (pattern, replacement) -> pattern.replace(text, replacement) }

    private fun fileName(sourceId: String): String = text(assetPath(sourceId)).substringAfterLast('/')
}
