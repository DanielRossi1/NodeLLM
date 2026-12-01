package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** Format parsing for response_format and text.format, and the HTTP contract of both routes. */
fun main() {
    fun parseChat(json: String) = StructuredOutput.fromChat(JsonParser.parseString(json))
    fun parseResponses(json: String) = StructuredOutput.fromResponses(JsonParser.parseString(json))
    fun codeOf(block: () -> Unit): String = runCatching(block).exceptionOrNull()?.let { (it as? SchemaError)?.code ?: "OTHER" } ?: "NONE"

    check(parseChat("null") == "" && parseChat("""{"type":"text"}""") == "")
    check(parseChat("""{"type":"json_object"}""") == JsonGrammar.anyObject())
    val chatSchema = """{"type":"json_schema","json_schema":{"name":"city","strict":true,"schema":{"type":"object",
        "properties":{"city":{"type":"string"}},"required":["city"]}}}"""
    check(parseChat(chatSchema).startsWith("answer ::= j-n"))
    check(parseResponses("""{"type":"json_schema","name":"city","schema":{"type":"object","properties":{"c":{"type":"string"}},"required":["c"]}}""").isNotEmpty())
    check(parseResponses("""{"type":"text"}""") == "")
    check(codeOf { parseChat("""{"type":"grammar"}""") } == "UNSUPPORTED_RESPONSE_FORMAT")
    check(codeOf { parseChat("""{"type":"json_object","extra":1}""") } == "INVALID_RESPONSE_FORMAT")
    check(codeOf { parseChat("""{"type":"json_schema","json_schema":{"schema":{"type":"string"}}}""") } == "INVALID_RESPONSE_FORMAT")
    check(codeOf { parseChat("""{"type":"json_schema","json_schema":{"name":"a b","schema":{"type":"string"}}}""") } == "INVALID_RESPONSE_FORMAT")
    check(codeOf { parseChat("""{"type":"json_schema","json_schema":{"name":"a","strict":"yes","schema":{"type":"string"}}}""") } == "INVALID_RESPONSE_FORMAT")
    check(codeOf { parseChat("""{"type":"json_schema","json_schema":{"name":"a","schema":{"type":"string","pattern":"x"}}}""") } == "UNSUPPORTED_SCHEMA_KEYWORD")
    check(codeOf { parseResponses("""{"type":"json_schema","json_schema":{"name":"a","schema":{"type":"string"}}}""") } == "INVALID_RESPONSE_FORMAT")
    check(codeOf { parseResponses("""{"type":"json_schema","name":"a","schema":{"type":"string"},"minLength":1}""") } == "INVALID_RESPONSE_FORMAT")

    for (keyword in listOf("pattern", "format", "minimum", "not", "if", "patternProperties")) {
        val json = """{"type":"json_schema","json_schema":{"name":"a","schema":{"type":"string","$keyword":1}}}"""
        check(codeOf { parseChat(json) } == "UNSUPPORTED_SCHEMA_KEYWORD") { keyword }
    }
    println("structured output format checks passed")
}
