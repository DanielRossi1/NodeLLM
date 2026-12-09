package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.ContextWindow

/**
 * Size of a tool result the model reads: a share of the context still free, so one long result cannot crowd out the answer.
 * A web page is re-paged to that size, so its nextOffset stays exact. Any other result keeps its start and end, and the marker
 * says how to read the omitted part.
 */
internal object ToolTruncation {
    const val MIN_CHARACTERS = 2_000
    /** The broker's full-output limit (32 KiB), the largest size a model result takes. */
    const val MAX_CHARACTERS = ToolOutputLimit.MAX_BYTES
    const val FETCH = "web.fetch"
    const val SEARCH = "web.search"

    /** A quarter of the free context, at about three characters per token; the 4096-character default when the window is unknown. */
    fun budget(window: ContextWindow?): Int {
        if (window == null) return ToolText.MODEL_CHARACTERS
        val free = (window.contextSize - window.promptTokensAfter - window.reservedOutputTokens).coerceAtLeast(0).toLong()
        return (free * 3 / 4).toInt().coerceIn(MIN_CHARACTERS, MAX_CHARACTERS)
    }

    /** [text] within [limit] characters: unchanged when it fits, otherwise re-paged (web pages) or cut with a marker. */
    fun modelText(tool: String, text: String, limit: Int): String {
        if (text.length <= limit) return text
        if (tool == FETCH) repage(text, limit)?.let { return it }
        return cut(text, limit, tool)
    }

    /** A page result (text, offset, totalCharacters) rendered again at [limit]; null for any other text. */
    private fun repage(text: String, limit: Int): String? {
        val page = runCatching { JsonParser.parseString(text) }.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val content = page.get("text")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return null
        val offset = page.get("offset")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: return null
        val total = page.get("totalCharacters")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: return null
        val fields = page.entrySet().filterNot { it.key in PAGE_KEYS }.associate { it.key to fieldValue(it.value) }
        return runCatching { ToolText.page(content, offset, total, fields, limit) }.getOrNull()
    }
    private val PAGE_KEYS = setOf("text", "offset", "nextOffset", "totalCharacters", "contentTrusted")

    /** Metadata copied from the page as it was parsed; only primitives are kept, nested values are dropped. */
    private fun fieldValue(value: com.google.gson.JsonElement): Any = when {
        value.isJsonPrimitive && value.asJsonPrimitive.isBoolean -> value.asBoolean
        value.isJsonPrimitive && value.asJsonPrimitive.isNumber -> value.asNumber
        value.isJsonPrimitive -> value.asString
        else -> ""
    }

    /** The start and the end of [text] within [limit], with the omitted count and how to continue in the middle. */
    fun cut(text: String, limit: Int, tool: String): String {
        if (text.length <= limit) return text
        val room = (limit - marker(tool, text.length).length).coerceAtLeast(0)
        val head = text.take(room / 2).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
        val tail = text.takeLast(room - room / 2).let { if (it.firstOrNull()?.isLowSurrogate() == true) it.drop(1) else it }
        val omitted = text.length - head.length - tail.length
        return head + marker(tool, omitted) + tail
    }

    /** The marker names the omitted count and the way to read the rest; its length is bounded by the largest count. */
    fun marker(tool: String, omitted: Int): String {
        val how = when (tool) {
            FETCH -> "Call web.fetch with a smaller offset to read the omitted part, or with the nextOffset value of the result for the next page."
            SEARCH -> "Narrow the query to read fewer, more specific results."
            else -> "Ask for a narrower part of the result, for example a shorter query or a smaller offset."
        }
        return "\n\n[output truncated: $omitted characters omitted. $how]\n\n"
    }
}
