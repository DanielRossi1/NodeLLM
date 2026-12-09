package nodellm.gateway

import nodellm.core.ArgumentType
import nodellm.core.ModelTool

/** Sample values for the one-call examples shown after a refused call: each required argument gets a valid value of its type. */
internal object ToolExamples {
    private val sampleText = mapOf("url" to "https://example.com/", "query" to "example query", "path" to "notes.md",
        "id" to "00000000-0000-0000-0000-000000000000", "question" to "Which option do you prefer?", "text" to "example text",
        "prefix" to "src/", "code" to "print(1 < 2)")

    /** A valid value of [name] for [schema]: the first choice, a number in range, true, a JSON array, or the sample text. */
    fun sample(schema: ModelTool, name: String): String = when (val type = schema.typeOf(name)) {
        is ArgumentType.Choice -> type.values.first()
        is ArgumentType.Integer -> type.min.coerceAtLeast(0).coerceAtMost(type.max).toString()
        ArgumentType.Boolean -> "true"
        ArgumentType.TextList -> "[\"Yes\",\"No\",\"Not sure\"]"
        ArgumentType.Text -> sampleText[name] ?: "value"
    }

    /** The required arguments with sample values, in schema order: the shape a correct call must have. */
    fun requiredArguments(schema: ModelTool): List<Pair<String, String>> =
        schema.arguments.filterNot { it.first in schema.optional }.map { (name, _) -> name to sample(schema, name) }
}
