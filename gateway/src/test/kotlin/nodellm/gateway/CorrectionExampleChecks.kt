package nodellm.gateway

import nodellm.core.*

/**
 * Every offered tool has a one-call example in the active protocol, and that example parses back to the same tool with
 * arguments the schema accepts. A correction that shows a broken example would teach the wrong shape.
 */
fun main() {
    val tools = ModelToolCatalog.schemas.values.toList() + listOf(UserQuestion.schema, CsvTool.schema, DocumentReadTool.schema,
        ProjectWriteTool.schema, ProjectWriteTool.readSchema, CodeRunTool.schemaFor(CodeRunTool.NAME, false)!!,
        CodeRunTool.schemaFor(CodeRunTool.NAME, true)!!)
    val protocols = listOf(ToolProtocols.QWEN_XML, ToolProtocols.MINICPM_XML, ToolProtocols.HERMES_JSON, ToolProtocols.GENERIC)
    var checked = 0
    for (protocol in protocols) for (schema in tools) {
        val example = ToolCallInstructions.correctionExample(protocol, schema.name, tools)
        check(example != null && example.isNotBlank()) { "no example for ${schema.name} in $protocol" }
        val markup = example.substring(example.indexOfFirst { it == '<' || it == '{' }.takeIf { it >= 0 } ?: 0)
        val parsed = ToolCallParsers.parse(protocol, markup)
        val call = parsed.calls.singleOrNull()
        check(call != null && call.name == schema.name && parsed.refusals.isEmpty()) { "example for ${schema.name} in $protocol does not parse: $markup" }
        check(schema.accepts(call!!.arguments)) { "example for ${schema.name} in $protocol is refused by the schema: ${call.arguments}" }
        checked++
    }
    // A tool that is not offered gets no example, so the correction never shows a tool the model cannot use.
    check(ToolCallInstructions.correctionExample(ToolProtocols.QWEN_XML, "not.offered", tools) == null) { "example for an absent tool" }
    println("CorrectionExampleChecks passed: $checked tool-protocol pairs")
}
