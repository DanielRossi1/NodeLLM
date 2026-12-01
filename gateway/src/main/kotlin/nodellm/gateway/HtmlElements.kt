package nodellm.gateway

/** One `<name attributes>body</name>` element; [start] and [end] delimit the whole element in the page. */
internal class HtmlElement(val attributes: String, val body: String, val start: Int, val end: Int)

/**
 * Linear replacement for `<name\b([^>]*)>(.*?)</name>` (ASCII case-insensitive, exact closing tag), which rescanned the
 * page for every opening tag left unclosed (audit S2 F4). It follows the same forward-only rules as [HtmlScan]:
 * - the opening tag ends at the first '>', so the attributes are the text up to it. The regex could instead end the tag at a
 *   later '>' when a quoted value contains one (for example class="result-link</A>"); that markup is refused here, a deliberate
 *   change: result markup that quotes '>' inside an attribute is refused;
 * - a tag rejected by [accepts] also rejects every `<name` nested inside it, because they share the same '>' and
 *   their attributes are suffixes of this one; the scan resumes after that '>';
 * - the closing tag is the first exact `</name>` after the opening tag, cached while the scan moves forward;
 * - when no closing tag follows, no later element can close either, so the scan stops.
 */
internal object HtmlElements {
    fun find(html: String, name: String, accepts: (String) -> Boolean): Sequence<HtmlElement> = sequence {
        val opener = "<$name"
        val closer = "</$name>"
        var at = html.indexOf(opener, ignoreCase = true)
        var close = -1
        while (at >= 0) {
            val afterName = at + opener.length
            if (afterName < html.length && isWord(html[afterName])) {
                at = html.indexOf(opener, at + 1, ignoreCase = true); continue
            }
            val tagEnd = html.indexOf('>', afterName)
            if (tagEnd < 0) break
            if (!accepts(html.substring(afterName, tagEnd))) {
                at = html.indexOf(opener, tagEnd + 1, ignoreCase = true); continue
            }
            if (close < tagEnd + 1) close = html.indexOf(closer, tagEnd + 1, ignoreCase = true)
            if (close < 0) break
            yield(HtmlElement(html.substring(afterName, tagEnd), html.substring(tagEnd + 1, close), at, close + closer.length))
            at = html.indexOf(opener, close + closer.length, ignoreCase = true)
        }
    }

    private fun isWord(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'
}
