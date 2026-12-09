package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
private val DEF_NAME = Regex("[A-Za-z0-9_-]{1,64}")

/** Compiles one schema node to a rule name. Object and array shapes live in [SchemaContainers]. */
class SchemaNodes(private val rules: SchemaRules) {
    private val containers = SchemaContainers(rules, this)

    fun compile(schema: JsonObject, depth: Int, root: Boolean = false): String {
        rules.visit(depth)
        SchemaKeywords.check(schema, root)
        schema.get("\$ref")?.let { return reference(schema, it, depth) }
        schema.get("enum")?.let { return enumeration(schema, it) }
        schema.get("const")?.let { return enumeration(schema, JsonArray().apply { add(it) }) }
        schema.get("anyOf")?.let { return alternatives(schema, "anyOf", it, depth, distinctTypes = false) }
        schema.get("oneOf")?.let { return alternatives(schema, "oneOf", it, depth, distinctTypes = true) }
        return when (val type = schema.get("type")) {
            null -> compileWithoutType(schema, depth)
            is JsonArray -> variants(schema, type, depth)
            else -> typed(schema, string(type, "type"), depth)
        }
    }

    private fun compileWithoutType(schema: JsonObject, depth: Int): String = when {
        schema.has("properties") || schema.has("required") -> containers.obj(schema, depth)
        schema.has("items") -> containers.array(schema, depth)
        else -> throw SchemaError("UNSUPPORTED_SCHEMA", "Every schema node needs a \"type\" in this converter.")
    }

    private fun typed(schema: JsonObject, type: String, depth: Int): String = when (type) {
        "object" -> containers.obj(schema, depth)
        "array" -> containers.array(schema, depth)
        "string" -> rules.rule("\"\\\"\" (j-char)${bounds(schema, "minLength", "maxLength", SchemaLimits.MAX_STRING_LENGTH)} \"\\\"\"")
        "number" -> rules.rule("j-number")
        "integer" -> rules.rule("j-integer")
        "boolean" -> rules.rule("\"true\" | \"false\"")
        "null" -> rules.rule("\"null\"")
        else -> throw SchemaError("UNSUPPORTED_SCHEMA", "Unsupported JSON Schema type \"${type.take(32)}\".")
    }

    /** `type: ["string", "null"]`: one alternative per listed type, each keeping the siblings that apply to it. */
    private fun variants(schema: JsonObject, types: JsonArray, depth: Int): String {
        val names = types.map { string(it, "type") }
        if (names.isEmpty() || names.distinct().size != names.size) throw SchemaError("INVALID_SCHEMA", "\"type\" lists must be non-empty and unique.")
        val branches = names.map { name -> typed(schema.deepCopy().apply { add("type", JsonPrimitive(name)) }, name, depth + 1) }
        return rules.rule("(${branches.joinToString(" | ")})")
    }

    private fun alternatives(schema: JsonObject, keyword: String, value: JsonElement, depth: Int, distinctTypes: Boolean): String {
        SchemaKeywords.siblingsWithin(schema, keyword, emptySet())
        val branches = value.takeIf { it.isJsonArray }?.asJsonArray ?: throw SchemaError("INVALID_SCHEMA", "\"$keyword\" must be an array.")
        if (branches.size() !in 1..SchemaLimits.MAX_ANY_OF) throw SchemaError("SCHEMA_TOO_LARGE", "\"$keyword\" allows 1 to ${SchemaLimits.MAX_ANY_OF} branches.")
        val objects = branches.map { it.takeIf { item -> item.isJsonObject }?.asJsonObject ?: throw SchemaError("UNSUPPORTED_SCHEMA", "Boolean schemas are not supported.") }
        if (distinctTypes) requireDisjoint(objects)
        return rules.rule("(${objects.joinToString(" | ") { compile(it, depth + 1) }})")
    }

    /** `oneOf` is an alternation only when the branches cannot match the same value. */
    private fun requireDisjoint(branches: List<JsonObject>) {
        val types = branches.map { branch -> branch.get("type")?.takeIf { it.isJsonPrimitive }?.asString
            ?: throw SchemaError("UNSUPPORTED_SCHEMA", "Each \"oneOf\" branch needs a single \"type\" in this converter.") }
        val overlapping = types.any { it == "integer" } && types.any { it == "number" }
        if (types.distinct().size != types.size || overlapping) throw SchemaError("UNSUPPORTED_SCHEMA",
            "\"oneOf\" branches must have distinct types; overlapping branches are not supported.")
    }

    private fun enumeration(schema: JsonObject, values: JsonElement): String {
        SchemaKeywords.siblingsWithin(schema, if (schema.has("const")) "const" else "enum", setOf("type"))
        val items = values.takeIf { it.isJsonArray }?.asJsonArray ?: throw SchemaError("INVALID_SCHEMA", "\"enum\" must be an array.")
        if (items.size() !in 1..SchemaLimits.MAX_ENUM_VALUES) throw SchemaError("SCHEMA_TOO_LARGE",
            "\"enum\" allows 1 to ${SchemaLimits.MAX_ENUM_VALUES} values.")
        val types = when (val type = schema.get("type")) {
            null -> null
            is JsonArray -> type.map { string(it, "type") }
            else -> listOf(string(type, "type"))
        }
        val literals = SchemaEnum.literals(items, types)
        return rules.rule("(${literals.joinToString(" | ") { GbnfText.literal(it) }})")
    }

    /** `$ref` to `#/$defs/<name>`, compiled once; a reference that re-enters its own definition is a cycle. */
    private fun reference(schema: JsonObject, value: JsonElement, depth: Int): String {
        SchemaKeywords.siblingsWithin(schema, "\$ref", emptySet())
        val pointer = string(value, "\$ref")
        val name = pointer.removePrefix("#/\$defs/").takeIf { pointer.startsWith("#/\$defs/") && DEF_NAME.matches(it) }
            ?: throw SchemaError("UNSUPPORTED_SCHEMA", "Only local \"#/\$defs/<name>\" references are supported.")
        if (rules.definitions.containsKey(name)) return rules.definitions[name]
            ?: throw SchemaError("UNSUPPORTED_SCHEMA", "Recursive \"\$ref\" is not supported.")
        val target = rules.defs.get(name)?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw SchemaError("INVALID_SCHEMA", "The \"\$ref\" target \"$name\" is not defined under \$defs.")
        rules.definitions[name] = null
        return compile(target, depth + 1).also { rules.definitions[name] = it }
    }

    private fun bounds(schema: JsonObject, low: String, high: String, limit: Int): String {
        val min = count(schema, low, limit) ?: 0
        val max = count(schema, high, limit)
        if (max != null && max < min) throw SchemaError("INVALID_SCHEMA", "\"$low\" is greater than \"$high\".")
        return repeat(min, max)
    }

    /** Non-negative integer keyword within [limit], or null when absent. */
    fun count(schema: JsonObject, key: String, limit: Int): Int? {
        val value = schema.get(key) ?: return null
        val number = value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString?.toIntOrNull()
            ?: throw SchemaError("INVALID_SCHEMA", "\"$key\" must be a whole number.")
        if (number !in 0..limit) throw SchemaError("SCHEMA_TOO_LARGE", "\"$key\" allows at most $limit.")
        return number
    }

    fun string(value: JsonElement, key: String): String = value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        ?: throw SchemaError("INVALID_SCHEMA", "\"$key\" must be a string.")

    /** Repetition of the single preceding atom, bounded: `{m,n}`, `{m,}` or `*`. */
    fun repeat(min: Int, max: Int?): String = when {
        max == null && min == 0 -> "*"
        max == null -> "{$min,}"
        min == 0 && max == 1 -> "?"
        min == max -> "{$min}"
        else -> "{$min,$max}"
    }
}
