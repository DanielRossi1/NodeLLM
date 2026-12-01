package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

/** Field-level checks for saved conversation records. Every failure names the field, never the value. */
internal object FieldRules {
    fun at(prefix: String, key: String) = if (prefix.isEmpty()) key else "$prefix.$key"
    fun fail(path: String, rule: String): Nothing = throw WorkspaceFieldInvalid(path, rule)
    fun check(ok: Boolean, path: String, rule: String) { if (!ok) fail(path, rule) }

    /** Runs [block]; a failure inside it is reported with [prefix] in front of its field path. */
    fun within(prefix: String, block: () -> Unit) {
        try { block() } catch (error: WorkspaceFieldInvalid) { throw WorkspaceFieldInvalid(at(prefix, error.path), error.rule) }
    }

    fun keys(value: JsonObject, required: Set<String>, optional: Set<String> = emptySet(), prefix: String = "") {
        value.keySet().firstOrNull { it !in required && it !in optional }?.let { fail(at(prefix, it), "unknown field") }
        required.firstOrNull { !value.has(it) }?.let { fail(at(prefix, it), "missing field") }
    }

    private fun primitive(value: JsonObject, key: String): JsonPrimitive? = value.get(key)?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive

    /** Text of at most [max] characters. */
    fun text(value: JsonObject, key: String, max: Int, prefix: String = ""): String {
        val field = primitive(value, key)
        if (field == null || !field.isString) fail(at(prefix, key), "must be text")
        check(field.asString.length <= max, at(prefix, key), "longer than $max characters")
        return field.asString
    }

    /** Text of at most [maxBytes] UTF-8 bytes. */
    fun bounded(value: JsonObject, key: String, maxBytes: Int, prefix: String = ""): String {
        val text = text(value, key, Int.MAX_VALUE, prefix)
        check(text.toByteArray().size <= maxBytes, at(prefix, key), "larger than $maxBytes bytes")
        return text
    }

    /** Text of at most [maxBytes] bytes, or JSON null. */
    fun nullableBounded(value: JsonObject, key: String, maxBytes: Int, prefix: String = ""): String? {
        val field = value.get(key)
        return if (field == null || field.isJsonNull) null else bounded(value, key, maxBytes, prefix)
    }

    fun flag(value: JsonObject, key: String, prefix: String = ""): Boolean {
        val field = primitive(value, key)
        if (field == null || !field.isBoolean) fail(at(prefix, key), "must be true or false")
        return field.asBoolean
    }

    /** Whole number in [min]..[max]. */
    fun number(value: JsonObject, key: String, min: Long, max: Long, prefix: String = ""): Long {
        val field = primitive(value, key)
        if (field == null || !field.isNumber) fail(at(prefix, key), "must be a number")
        val exact = runCatching { field.asBigDecimal.longValueExact() }.getOrNull() ?: fail(at(prefix, key), "must be a whole number")
        check(exact in min..max, at(prefix, key), "outside $min to $max")
        return exact
    }

    /** Whole number in [min]..[max], or JSON null. */
    fun nullableNumber(value: JsonObject, key: String, min: Long, max: Long, prefix: String = ""): Long? {
        val field = value.get(key)
        return if (field == null || field.isJsonNull) null else number(value, key, min, max, prefix)
    }

    fun obj(value: JsonObject, key: String, prefix: String = ""): JsonObject {
        val field = value.get(key)
        if (field == null || !field.isJsonObject) fail(at(prefix, key), "must be an object")
        return field.asJsonObject
    }

    fun rows(value: JsonObject, key: String, max: Int, prefix: String = ""): List<JsonObject> {
        val field = value.get(key)
        if (field == null || !field.isJsonArray) fail(at(prefix, key), "must be a list")
        val list: JsonArray = field.asJsonArray
        check(list.size() <= max, at(prefix, key), "more than $max entries")
        return list.mapIndexed { index, element ->
            if (!element.isJsonObject) fail("${at(prefix, key)}[$index]", "must be an object")
            element.asJsonObject
        }
    }
}
