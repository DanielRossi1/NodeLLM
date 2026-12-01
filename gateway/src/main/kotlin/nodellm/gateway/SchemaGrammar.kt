package nodellm.gateway

import com.google.gson.JsonObject

/** Compiles a client JSON Schema to a GBNF body defining `answer`. Every refusal is a [SchemaError]; nothing is dropped silently. */
object SchemaGrammar {
    fun compile(schema: JsonObject): String {
        val size = schema.toString().toByteArray(Charsets.UTF_8).size
        if (size > SchemaLimits.MAX_SCHEMA_BYTES) throw SchemaError("SCHEMA_TOO_LARGE",
            "The JSON Schema is $size bytes; the limit is ${SchemaLimits.MAX_SCHEMA_BYTES}.")
        val defs = schema.get("\$defs")?.let { value ->
            value.takeIf { it.isJsonObject }?.asJsonObject ?: throw SchemaError("INVALID_SCHEMA", "\"\$defs\" must be an object.")
        } ?: JsonObject()
        val rules = SchemaRules(defs)
        val nodes = SchemaNodes(rules)
        val root = nodes.compile(schema, depth = 1, root = true)
        // Definitions that nothing references are still checked, so an unsupported keyword cannot hide in them.
        for (name in defs.keySet()) nodes.compile(JsonObject().apply { addProperty("\$ref", "#/\$defs/$name") }, depth = 2)
        val grammar = rules.emit(root) + JsonGrammar.HEADER
        val bytes = grammar.toByteArray(Charsets.UTF_8).size
        if (bytes > SchemaLimits.MAX_GRAMMAR_BYTES) throw SchemaError("SCHEMA_TOO_LARGE",
            "The compiled grammar is $bytes bytes; the limit is ${SchemaLimits.MAX_GRAMMAR_BYTES}.")
        return grammar
    }
}
