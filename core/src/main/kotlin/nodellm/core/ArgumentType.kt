package nodellm.core

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser

/**
 * Type of one tool argument. Arguments travel as strings; the type decides which spellings a small model may write
 * ("yes", "3", "[...]") and the one canonical text the tool receives. Values that cannot be read as the type are refused.
 */
sealed class ArgumentType {
    /** The canonical text of [raw], or null when [raw] cannot be read as this type. Never guesses a value. */
    abstract fun coerce(raw: String): String?

    /** Free text: passed through unchanged. */
    object Text : ArgumentType() {
        override fun coerce(raw: String): String = raw
    }

    /** A whole decimal number in [min]..[max]; no fractions, exponents, NaN or Infinity. */
    data class Integer(val min: Long, val max: Long) : ArgumentType() {
        init { require(min <= max) { "Integer range is empty" } }
        override fun coerce(raw: String): String? {
            val text = raw.trim()
            if (!INTEGER.matches(text)) return null
            return text.toLong().takeIf { it in min..max }?.toString()
        }
    }

    /** true or false; the common yes/no spellings in English and Italian are read as well. */
    object Boolean : ArgumentType() {
        private val TRUE = setOf("true", "yes", "y", "on", "1", "si", "sì")
        private val FALSE = setOf("false", "no", "n", "off", "0")
        override fun coerce(raw: String): String? = when (raw.trim().lowercase()) {
            in TRUE -> "true"
            in FALSE -> "false"
            else -> null
        }
    }

    /** One of [values], matched exactly first, then ignoring case and surrounding blanks (a tab is a value, so it is not trimmed first). */
    data class Choice(val values: List<String>) : ArgumentType() {
        init { require(values.isNotEmpty() && values.distinct().size == values.size) { "Choices must be distinct and non-empty" } }
        override fun coerce(raw: String): String? =
            values.firstOrNull { it == raw } ?: values.firstOrNull { it.equals(raw.trim(), ignoreCase = true) }
    }

    /** A JSON array of strings. JSON-looking text is canonicalised; anything else is refused. */
    object TextList : ArgumentType() {
        override fun coerce(raw: String): String? {
            val text = raw.trim()
            if (!text.startsWith("[")) return null
            val parsed = runCatching { JsonParser.parseString(text) }.getOrNull() ?: return null
            if (!parsed.isJsonArray) return null
            val items = parsed.asJsonArray
            if (!items.all { it.isJsonPrimitive && it.asJsonPrimitive.isString }) return null
            return CANONICAL.toJson(items.map { it.asString })
        }
    }

    companion object {
        private val INTEGER = Regex("[+-]?[0-9]{1,18}")
        /** Canonical JSON text without HTML escaping, so "a<b" stays as written. */
        private val CANONICAL = GsonBuilder().disableHtmlEscaping().create()
    }
}
