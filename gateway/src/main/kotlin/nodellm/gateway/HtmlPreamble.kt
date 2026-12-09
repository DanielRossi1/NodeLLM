package nodellm.gateway

/**
 * Puts a script at the very start of an HTML document, before any script of the page runs. Evaluating it after the page has
 * started loads races with the page (served from memory it parses at once), and leaves frames the page creates untouched.
 * The tag goes after `<head>` or `<html>` when present, else after a doctype, else first; the document stays in standards mode.
 */
object HtmlPreamble {
    private val anchors = listOf(Regex("<head(\\s[^>]*)?>", RegexOption.IGNORE_CASE), Regex("<html(\\s[^>]*)?>", RegexOption.IGNORE_CASE), Regex("<!doctype[^>]*>", RegexOption.IGNORE_CASE))

    fun inject(body: ByteArray, script: String): ByteArray {
        val head = String(body, 0, minOf(body.size, WINDOW), Charsets.ISO_8859_1)
        val at = anchors.firstNotNullOfOrNull { it.find(head)?.range?.last?.plus(1) } ?: 0
        val tag = "<script>$script</script>".toByteArray(Charsets.UTF_8)
        return body.copyOfRange(0, at) + tag + body.copyOfRange(at, body.size)
    }
    private const val WINDOW = 4096
}
