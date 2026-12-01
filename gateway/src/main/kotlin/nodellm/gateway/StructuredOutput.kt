package nodellm.gateway

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import nodellm.core.StructuredGrammarKind

/**
 * Client output formats (`response_format` on Chat Completions, `text.format` on Responses) as a runtime grammar body.
 * An empty result means unconstrained text. Refusals are [SchemaError] values with stable codes.
 */
object StructuredOutput {
    private val schemaName = Regex("[A-Za-z0-9_-]{1,64}")
    private val schemaKeys = setOf("name", "schema", "strict", "description")

    fun fromChat(value: JsonElement?): String = parse(value, "response_format", nested = true)

    fun fromResponses(value: JsonElement?): String = parse(value, "text.format", nested = false)

    private fun parse(value: JsonElement?, label: String, nested: Boolean): String {
        if (value == null || value.isJsonNull) return ""
        val format = value.takeIf { it.isJsonObject }?.asJsonObject ?: invalid("$label must be an object.")
        val type = format.get("type")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        return when (type) {
            "text" -> { only(format, setOf("type"), label); "" }
            "json_object" -> { only(format, setOf("type"), label); JsonGrammar.anyObject() }
            "json_schema" -> SchemaGrammar.compile(schemaFields(format, label, nested))
            else -> throw SchemaError("UNSUPPORTED_RESPONSE_FORMAT",
                "$label type must be text, json_object or json_schema, not \"${type?.take(32) ?: ""}\".")
        }
    }

    /** Chat nests the schema under `json_schema`; Responses keeps `name`, `schema` beside `type`. Returns the checked schema. */
    private fun schemaFields(format: JsonObject, label: String, nested: Boolean): JsonObject {
        val fields = if (nested) {
            only(format, setOf("type", "json_schema"), label)
            format.get("json_schema")?.takeIf { it.isJsonObject }?.asJsonObject ?: invalid("$label.json_schema must be an object.")
        } else format
        only(fields, if (nested) schemaKeys else schemaKeys + "type", label)
        val name = fields.get("name")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        if (name == null || !schemaName.matches(name)) invalid("$label.name must be 1-64 letters, digits, '_' or '-'.")
        val strict = fields.get("strict")
        if (strict != null && !(strict.isJsonPrimitive && strict.asJsonPrimitive.isBoolean)) invalid("$label.strict must be a boolean.")
        return fields.get("schema")?.takeIf { it.isJsonObject }?.asJsonObject ?: invalid("$label.schema must be an object.")
    }

    private fun only(format: JsonObject, allowed: Set<String>, label: String) {
        val extra = format.keySet().firstOrNull { it !in allowed }
        if (extra != null) throw SchemaError("INVALID_RESPONSE_FORMAT", "$label does not accept \"${extra.take(64)}\".")
    }

    private fun invalid(message: String): Nothing = throw SchemaError("INVALID_RESPONSE_FORMAT", message)
}

/** Applies a compiled grammar to the generation; an empty grammar leaves the request unchanged. */
fun GenerationRequest.withStructuredGrammar(grammar: String): GenerationRequest =
    if (grammar.isEmpty()) this else copy(parameters = parameters.copy(structuredGrammar = grammar, structuredGrammarKind = StructuredGrammarKind.RESPONSE_FORMAT))
