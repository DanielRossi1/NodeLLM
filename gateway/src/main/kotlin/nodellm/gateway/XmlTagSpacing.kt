package nodellm.gateway

import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * Normalizes the structural tags of the MiniCPM XML protocol (and of the Qwen tag names) before parsing.
 * Tolerated between tags: stray spaces (`< param name=`, `</ param>`) and a run of '<' before a tag (`<<param name=`,
 * `< <function name=`), each rewritten to a single '<'. Only tags with the protocol's own shape are rewritten.
 *
 * Parameter values and CDATA are copied byte for byte: code such as `a << 2`, `x <<= 1` or `"<<param"` keeps its
 * characters. A value ends at the closing `</param>` tag, and a run of '<' directly before that tag belongs to the tag.
 */
internal object XmlTagSpacing {
    /** One or more '<' (each optionally followed by spaces) before the tag name. */
    private const val LEAD = "<(?:[ \\t]*<)*[ \\t]*"
    /** Opening tag of a call, with the same spacing tolerance. */
    val callStart: Regex = Regex("${LEAD}function\\s+name\\s*=")
    /** Closing tag of a call, with the same spacing tolerance. */
    val callEnd: Regex = Regex("${LEAD}/[ \\t]*function[ \\t]*>")

    private const val CDATA_START = "<![CDATA["
    private val candidate: Pattern = Pattern.compile("<(?:[ \\t]*<)*[ \\t]*/?[ \\t]*(?:function|param|parameter|calls)")
    private val valueClose: Pattern = Pattern.compile("$LEAD/[ \\t]*param(?:eter)?[ \\t]*>")

    private class Token(val pattern: Pattern, val opensValue: Boolean, val render: (Matcher) -> String)
    private class Hit(val start: Int, val end: Int, val replacement: String, val opensValue: Boolean)

    private val tokens = listOf(
        Token(Pattern.compile("$LEAD(param)(\\s+name\\s*=)"), true, ::openTag),
        Token(Pattern.compile("$LEAD(parameter)(=)"), true, ::openTag),
        Token(Pattern.compile("$LEAD(function)(\\s+name\\s*=|=)"), false, ::openTag),
        Token(Pattern.compile("$LEAD/[ \\t]*(function|param|parameter)[ \\t]*>"), false, ::closeTag),
        Token(Pattern.compile("$LEAD(/?)[ \\t]*calls[ \\t]*>"), false, ::callsTag),
    )

    fun normalize(text: String): String {
        val out = StringBuilder(text.length)
        var pos = 0
        var inValue = false
        while (pos < text.length) {
            if (text.startsWith(CDATA_START, pos)) {
                val end = text.indexOf("]]>", pos + CDATA_START.length)
                val stop = if (end < 0) text.length else end + 3
                out.append(text, pos, stop)
                pos = stop
                continue
            }
            if (inValue) {
                val close = valueClose.matcher(text).region(pos, text.length)
                val limit = if (close.find()) close.start() else text.length
                val cdata = text.indexOf(CDATA_START, pos).let { if (it < 0 || it > limit) limit else it }
                out.append(text, pos, cdata)
                pos = cdata
                if (pos == limit) inValue = false
                continue
            }
            val hit = nextTag(text, pos)
            if (hit == null) { out.append(text, pos, text.length); break }
            out.append(text, pos, hit.start).append(hit.replacement)
            pos = hit.end
            if (hit.opensValue) {
                val close = text.indexOf('>', pos)
                if (close < 0) { out.append(text, pos, text.length); break }
                out.append(text, pos, close + 1)
                pos = close + 1
                inValue = true
            }
        }
        return out.toString()
    }

    /** The next tag of protocol shape at or after [from]; a '<' that starts no such tag stays text. */
    private fun nextTag(text: String, from: Int): Hit? {
        val finder = candidate.matcher(text)
        var at = from
        while (at < text.length && finder.find(at)) {
            tokenAt(text, finder.start())?.let { return it }
            at = finder.start() + 1
        }
        return null
    }

    private fun tokenAt(text: String, start: Int): Hit? {
        for (token in tokens) {
            val matcher = token.pattern.matcher(text).region(start, text.length)
            if (matcher.lookingAt()) return Hit(start, matcher.end(), token.render(matcher), token.opensValue)
        }
        return null
    }

    private fun openTag(matcher: Matcher): String = "<" + matcher.group(1) + matcher.group(2)
    private fun closeTag(matcher: Matcher): String = "</" + matcher.group(1) + ">"
    private fun callsTag(matcher: Matcher): String = "<" + matcher.group(1) + "calls>"
}
