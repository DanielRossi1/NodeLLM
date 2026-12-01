package nodellm.gateway

import com.google.gson.JsonObject

/**
 * Object and array shapes. Members keep their declared order. Optional members use two rule chains
 * (nothing emitted yet / something emitted), so the grammar grows linearly with the property count.
 */
class SchemaContainers(private val rules: SchemaRules, private val nodes: SchemaNodes) {
    private val separator = "j-ws \",\" j-ws"

    fun obj(schema: JsonObject, depth: Int): String {
        val properties = schema.get("properties")?.let { value ->
            value.takeIf { it.isJsonObject }?.asJsonObject ?: throw SchemaError("INVALID_SCHEMA", "\"properties\" must be an object.")
        } ?: JsonObject()
        if (properties.size() > SchemaLimits.MAX_PROPERTIES) throw SchemaError("SCHEMA_TOO_LARGE",
            "An object allows at most ${SchemaLimits.MAX_PROPERTIES} properties.")
        val required = requiredNames(schema, properties)
        val additional = schema.get("additionalProperties")
        if (additional != null && !(additional.isJsonPrimitive && additional.asJsonPrimitive.isBoolean && !additional.asBoolean))
            throw SchemaError("UNSUPPORTED_SCHEMA", "Only \"additionalProperties\": false is supported; extra keys are never generated.")
        val members = properties.entrySet().map { (name, value) ->
            val child = value.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw SchemaError("UNSUPPORTED_SCHEMA", "Boolean property schemas are not supported.")
            Member(GbnfText.literal(GbnfText.jsonString(name)), nodes.compile(child, depth + 1), name in required)
        }
        var more = rules.rule("\"\"")
        var first = more
        for (member in members.asReversed()) {
            val entry = "${member.key} j-ws \":\" j-ws ${member.value}"
            val nextMore = more
            val nextFirst = first
            more = rules.rule(if (member.required) "$separator $entry $nextMore" else "($separator $entry $nextMore) | $nextMore")
            first = rules.rule(if (member.required) "$entry $nextMore" else "($entry $nextMore) | $nextFirst")
        }
        return rules.rule("\"{\" j-ws $first j-ws \"}\"")
    }

    private class Member(val key: String, val value: String, val required: Boolean)

    private fun requiredNames(schema: JsonObject, properties: JsonObject): Set<String> {
        val list = schema.get("required") ?: return emptySet()
        if (!list.isJsonArray) throw SchemaError("INVALID_SCHEMA", "\"required\" must be an array.")
        val names = list.asJsonArray.map { element ->
            element.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                ?: throw SchemaError("INVALID_SCHEMA", "\"required\" entries must be strings.")
        }
        if (names.size > SchemaLimits.MAX_REQUIRED) throw SchemaError("SCHEMA_TOO_LARGE",
            "\"required\" allows at most ${SchemaLimits.MAX_REQUIRED} names.")
        if (names.distinct().size != names.size || names.any { !properties.has(it) })
            throw SchemaError("INVALID_SCHEMA", "\"required\" names must be unique properties.")
        return names.toSet()
    }

    fun array(schema: JsonObject, depth: Int): String {
        val items = schema.get("items")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw SchemaError("UNSUPPORTED_SCHEMA", "An array needs an \"items\" schema in this converter.")
        val element = nodes.compile(items, depth + 1)
        val min = nodes.count(schema, "minItems", SchemaLimits.MAX_ITEMS) ?: 0
        val max = nodes.count(schema, "maxItems", SchemaLimits.MAX_ITEMS)
        if (max != null && max < min) throw SchemaError("INVALID_SCHEMA", "\"minItems\" is greater than \"maxItems\".")
        // Each further element is "separator element", repeated within the remaining bounds.
        fun tail(low: Int, high: Int?): String =
            if (high == 0) "" else "($separator $element)${nodes.repeat(low, high)}"
        val body = when {
            max == 0 -> "\"[\" j-ws \"]\""
            min == 0 -> "\"[\" j-ws ($element ${tail(0, max?.minus(1))})? j-ws \"]\""
            else -> "\"[\" j-ws $element ${tail(min - 1, max?.minus(1))} j-ws \"]\""
        }
        return rules.rule(body)
    }
}
