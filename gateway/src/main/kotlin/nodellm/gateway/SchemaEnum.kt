package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonElement
private val INTEGER_LITERAL = Regex("-?(0|[1-9][0-9]*)")

/** Scalar `enum`/`const` values as exact JSON text, each checked against the sibling `type` (or any listed type). */
object SchemaEnum {
    fun literals(items: JsonArray, types: List<String>?): List<String> =
        items.map { item -> literal(item, types) }.distinct()

    private fun literal(item: JsonElement, types: List<String>?): String {
        if (!item.isJsonPrimitive && !item.isJsonNull) throw SchemaError("UNSUPPORTED_SCHEMA", "Enum and const support scalar values only.")
        val text = when {
            item.isJsonNull -> "null"
            item.asJsonPrimitive.isString -> GbnfText.jsonString(item.asString)
            item.asJsonPrimitive.isBoolean -> item.asBoolean.toString()
            else -> item.asString
        }
        if (text.length > SchemaLimits.MAX_ENUM_TEXT) throw SchemaError("SCHEMA_TOO_LARGE", "Enum values allow ${SchemaLimits.MAX_ENUM_TEXT} characters.")
        if (types != null && types.none { matches(item, it) }) throw SchemaError("INVALID_SCHEMA", "An enum value does not match the sibling \"type\".")
        return text
    }

    private fun matches(item: JsonElement, type: String): Boolean = when (type) {
        "string" -> item.isJsonPrimitive && item.asJsonPrimitive.isString
        "boolean" -> item.isJsonPrimitive && item.asJsonPrimitive.isBoolean
        "null" -> item.isJsonNull
        "number" -> item.isJsonPrimitive && item.asJsonPrimitive.isNumber
        "integer" -> item.isJsonPrimitive && item.asJsonPrimitive.isNumber && INTEGER_LITERAL.matches(item.asString)
        else -> false
    }
}
