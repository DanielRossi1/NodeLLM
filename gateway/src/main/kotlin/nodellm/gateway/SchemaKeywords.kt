package nodellm.gateway

import com.google.gson.JsonObject

/** The JSON Schema keywords the converter understands. Anything else is refused by name, never ignored. */
object SchemaKeywords {
    /** Annotations that do not restrict the output: accepted and ignored. */
    private val annotations = setOf("title", "description", "\$comment", "\$schema", "default", "examples")
    private val constraints = setOf("type", "properties", "required", "additionalProperties", "items", "minItems", "maxItems",
        "minLength", "maxLength", "enum", "const", "anyOf", "oneOf", "\$ref")

    /** Refuses unknown keywords; `$defs` is allowed only at the root, where `$ref` resolves. */
    fun check(schema: JsonObject, root: Boolean) {
        for (key in schema.keySet()) {
            when {
                key in annotations || key in constraints -> Unit
                key == "\$defs" && root -> Unit
                else -> throw SchemaError("UNSUPPORTED_SCHEMA_KEYWORD",
                    "Unsupported JSON Schema keyword \"${key.take(64)}\"${if (key == "\$defs") " outside the root schema" else ""}.")
            }
        }
    }

    /** A keyword that combines with others only through an allowed set: siblings outside it would be silently dropped. */
    fun siblingsWithin(schema: JsonObject, keyword: String, allowed: Set<String>) {
        val extra = schema.keySet().filter { it !in annotations && it != keyword && it !in allowed }
        if (extra.isNotEmpty()) throw SchemaError("UNSUPPORTED_SCHEMA",
            "\"$keyword\" cannot be combined with \"${extra.first().take(64)}\" in this converter.")
    }
}
