package nodellm.gateway

/**
 * Linear HTML region helpers for [WebText]. They replace regexes whose lazy ".*?" rescanned the rest of the page for every
 * unclosed opening tag (ReDoS, audit S2 F4). Every query runs in amortised O(n): closing tags are indexed once and the
 * next '>' is cached, since callers move strictly forward through the page.
 */
internal object HtmlScan {
    private val dropped = setOf("script", "style", "noscript", "svg", "form", "head", "nav", "footer", "header")
    private const val MAXIMUM_TAG_LENGTH = 8192

    /** Content of the first `<main>` element that has a closing tag; the whole page otherwise, as before. */
    fun mainContent(html: String): String {
        val tags = Markup(html, setOf("main"))
        var at = html.indexOf('<')
        while (at >= 0) {
            if (tags.nameAt(at) == "main") {
                val open = tags.nextGreater(at + 5)
                if (open < 0) return html
                val close = tags.closerAfter("main", open + 1) ?: return html
                return html.substring(open + 1, close.start)
            }
            at = html.indexOf('<', at + 1)
        }
        return html
    }

    /** Removes `<script>`, `<style>`, ... elements with their content; an unclosed opening tag is left for [removeTags]. */
    fun removeDropped(html: String): String {
        val tags = Markup(html, dropped)
        val out = StringBuilder(html.length)
        var copied = 0
        var at = html.indexOf('<')
        while (at >= 0) {
            val end = droppedEnd(tags, at)
            if (end > at) {
                out.append(html, copied, at).append(' ')
                copied = end
                at = html.indexOf('<', end)
            } else at = html.indexOf('<', at + 1)
        }
        return out.append(html, copied, html.length).toString()
    }

    /** Replaces tags of at most 8192 characters, as `<[^>]{0,8192}>` did, with a space. */
    fun removeTags(html: String): String {
        val tags = Markup(html, emptySet())
        val out = StringBuilder(html.length)
        var copied = 0
        var at = html.indexOf('<')
        while (at >= 0) {
            val close = tags.nextGreater(at + 1)
            if (close >= 0 && close - at - 1 <= MAXIMUM_TAG_LENGTH) {
                out.append(html, copied, at).append(' ')
                copied = close + 1
                at = html.indexOf('<', close + 1)
            } else at = html.indexOf('<', at + 1)
        }
        return out.append(html, copied, html.length).toString()
    }

    /** End (exclusive) of a dropped element starting at [at], or -1 when it has no opening or closing tag. */
    private fun droppedEnd(tags: Markup, at: Int): Int {
        val name = tags.nameAt(at) ?: return -1
        if (name !in dropped) return -1
        val open = tags.nextGreater(at + 1 + name.length)
        if (open < 0) return -1
        return tags.closerAfter(name, open + 1)?.end ?: -1
    }
}

/** Index of closing tags by element name plus a forward-only cache of the next '>'. */
internal class Markup(private val html: String, names: Set<String>) {
    class Closer(val start: Int, val end: Int)
    private val closers = HashMap<String, MutableList<Closer>>()
    private var greaterFrom = 0
    private var greaterAt = -2

    init {
        var at = html.indexOf("</")
        while (at >= 0) {
            var nameEnd = at + 2
            while (nameEnd < html.length && isWord(html[nameEnd])) nameEnd++
            val name = html.substring(at + 2, nameEnd).lowercase()
            if (name in names) {
                var close = nameEnd
                while (close < html.length && isSpace(html[close])) close++
                if (close < html.length && html[close] == '>') closers.getOrPut(name) { mutableListOf() }.add(Closer(at, close + 1))
            }
            at = html.indexOf("</", maxOf(at + 2, nameEnd))
        }
    }

    /** Lower-case ASCII name of the element whose '<' is at [at] and whose name ends at a word boundary, or null. */
    fun nameAt(at: Int): String? {
        if (html[at] != '<') return null
        var end = at + 1
        while (end < html.length && isWord(html[end])) end++
        return if (end == at + 1) null else html.substring(at + 1, end).lowercase()
    }

    /** First closing tag of [name] starting at or after [from], binary search over the index. */
    fun closerAfter(name: String, from: Int): Closer? {
        val list = closers[name] ?: return null
        var low = 0
        var high = list.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (list[middle].start < from) low = middle + 1 else high = middle
        }
        return list.getOrNull(low)
    }

    /** Index of the first '>' at or after [from], or -1; queries must not move backwards. */
    fun nextGreater(from: Int): Int {
        if (greaterAt == -1 && from >= greaterFrom) return -1
        if (greaterAt >= from && from >= greaterFrom) return greaterAt
        greaterFrom = from
        greaterAt = html.indexOf('>', from)
        return greaterAt
    }

    private fun isWord(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'
    private fun isSpace(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000B' || c == '\u000C'
}
