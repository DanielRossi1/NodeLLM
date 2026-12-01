package nodellm.gateway

import com.google.gson.JsonParser

/** Converter contract: supported schemas compile to the expected rules; every other construct is refused with its code. */
fun main() {
    fun compile(json: String) = SchemaGrammar.compile(JsonParser.parseString(json).asJsonObject)
    fun refused(json: String, code: String, fragment: String) {
        val error = runCatching { compile(json) }.exceptionOrNull() as? SchemaError
            ?: throw IllegalStateException("Expected refusal $code for $json")
        check(error.code == code && error.message!!.contains(fragment)) { "Wrong refusal ${error.code}: ${error.message} for $json" }
    }

    val city = compile("""{"type":"object","properties":{"city":{"type":"string"},"days":{"type":"integer"},"sunny":{"type":"boolean"}},
        "required":["city","days"],"additionalProperties":false}""")
    check(city.startsWith("answer ::= j-n") && city.contains("\"\\\"city\\\"\"") && city.contains("\"\\\"days\\\"\"")) { city }
    check(city.contains("j-integer") && city.contains("\"true\" | \"false\"") && city.trimEnd().endsWith("j-integer ::= \"-\"? (\"0\" | [1-9] [0-9]{0,15})"))
    check(compile("""{"type":"string","minLength":2,"maxLength":5}""").contains("(j-char){2,5}"))
    check(compile("""{"type":"string","minLength":3}""").contains("(j-char){3,}"))
    check(compile("""{"type":"array","items":{"type":"integer"},"minItems":1,"maxItems":3}""").contains("{0,2}"))
    check(compile("""{"type":"array","items":{"type":"integer"}}""").contains(")*"))
    check(compile("""{"type":["string","null"]}""").contains("\"null\""))
    check(compile("""{"enum":["ok","error",2,true,null]}""").contains("\\\"ok\\\"") && compile("""{"const":"x"}""").isNotEmpty())
    check(compile("""{"anyOf":[{"type":"string"},{"type":"integer"}]}""").contains(" | "))
    check(compile("""{"oneOf":[{"type":"string"},{"type":"null"}]}""").isNotEmpty())
    check(compile("""{"type":"object","properties":{"id":{"type":"integer"}},"required":["id"]}""").let { !it.contains("j-object") })
    check(compile("""{"${'$'}defs":{"n":{"type":"integer"}},"type":"object","properties":{"a":{"${'$'}ref":"#/${'$'}defs/n"}},"required":["a"]}""").isNotEmpty())
    check(JsonGrammar.anyObject().contains("answer ::= j-object"))
    check(JsonGrammar.anyObject().contains("j-ws ::= [ \\t\\n\\r]{0,16}"))

    refused("""{"type":"string","pattern":"^a"}""", "UNSUPPORTED_SCHEMA_KEYWORD", "\"pattern\"")
    refused("""{"type":"string","format":"date"}""", "UNSUPPORTED_SCHEMA_KEYWORD", "\"format\"")
    refused("""{"type":"integer","minimum":0}""", "UNSUPPORTED_SCHEMA_KEYWORD", "\"minimum\"")
    refused("""{"type":"string","not":{"type":"integer"}}""", "UNSUPPORTED_SCHEMA_KEYWORD", "\"not\"")
    refused("""{"if":{"type":"string"},"then":{"type":"string"}}""", "UNSUPPORTED_SCHEMA_KEYWORD", "\"if\"")
    refused("""{"allOf":[{"type":"string"}]}""", "UNSUPPORTED_SCHEMA_KEYWORD", "\"allOf\"")
    refused("""{"type":"object","patternProperties":{"a":{}}}""", "UNSUPPORTED_SCHEMA_KEYWORD", "\"patternProperties\"")
    refused("""{"type":"object","properties":{"a":{"type":"string","uniqueItems":true}}}""", "UNSUPPORTED_SCHEMA_KEYWORD", "\"uniqueItems\"")
    refused("""{"type":"object","properties":{"a":{"${'$'}defs":{}, "type":"string"}}}""", "UNSUPPORTED_SCHEMA_KEYWORD", "outside the root")
    refused("""{"type":"object","additionalProperties":true}""", "UNSUPPORTED_SCHEMA", "additionalProperties")
    refused("""{"type":"object","additionalProperties":{"type":"string"}}""", "UNSUPPORTED_SCHEMA", "additionalProperties")
    refused("""{"${'$'}defs":{"a":{"${'$'}ref":"#/${'$'}defs/a"}},"type":"object","properties":{"x":{"${'$'}ref":"#/${'$'}defs/a"}}}""", "UNSUPPORTED_SCHEMA", "Recursive")
    refused("""{"${'$'}ref":"#/definitions/x"}""", "UNSUPPORTED_SCHEMA", "Only local")
    refused("""{"${'$'}defs":{"a":{"type":"string"}},"type":"object","properties":{"x":{"${'$'}ref":"#/${'$'}defs/missing"}}}""", "INVALID_SCHEMA", "not defined")
    refused("""{"type":"string","minLength":4,"maxLength":2}""", "INVALID_SCHEMA", "greater than")
    refused("""{"type":"string","maxLength":257}""", "SCHEMA_TOO_LARGE", "at most 256")
    refused("""{"type":"array","items":{"type":"integer"},"maxItems":33}""", "SCHEMA_TOO_LARGE", "at most 32")
    refused("""{"type":"array","items":{"type":"integer"},"minItems":3,"maxItems":2}""", "INVALID_SCHEMA", "greater than")
    refused("""{"type":"array"}""", "UNSUPPORTED_SCHEMA", "items")
    refused("""{"type":"object","properties":{"a":{"type":"string"}},"required":["b"]}""", "INVALID_SCHEMA", "required")
    refused("""{"enum":[1,2,{"a":1}]}""", "UNSUPPORTED_SCHEMA", "scalar")
    refused("""{"type":"integer","enum":["1"]}""", "INVALID_SCHEMA", "type")
    refused("""{"anyOf":[{"type":"integer"},{"type":"integer"},{"type":"integer"},{"type":"integer"},{"type":"integer"}]}""", "SCHEMA_TOO_LARGE", "branches")
    refused("""{"oneOf":[{"type":"integer"},{"type":"number"}]}""", "UNSUPPORTED_SCHEMA", "distinct types")
    refused("""{"anyOf":[{"type":"string"}],"minLength":2}""", "UNSUPPORTED_SCHEMA", "cannot be combined")
    refused("""{"type":"string","pattern":"a","description":"ok"}""", "UNSUPPORTED_SCHEMA_KEYWORD", "pattern")
    refused("""{"type":"unknown"}""", "UNSUPPORTED_SCHEMA", "type")

    check(compile("""{"type":["string","null"],"enum":["a",null]}""").isNotEmpty())
    refused("""{"type":["string","null"],"enum":["a",1]}""", "INVALID_SCHEMA", "type")
    val wide = (1..33).joinToString(",") { "\"p$it\":{\"type\":\"string\"}" }
    refused("""{"type":"object","properties":{$wide}}""", "SCHEMA_TOO_LARGE", "32 properties")
    val tooDeep = (1..9).fold("""{"type":"string"}""") { inner, _ -> """{"type":"object","properties":{"x":$inner}}""" }
    refused(tooDeep, "SCHEMA_TOO_DEEP", "deeper")
    val defs = (1..300).joinToString(",") { "\"d$it\":{\"type\":\"integer\"}" }
    refused("""{"${'$'}defs":{$defs},"type":"integer"}""", "SCHEMA_TOO_LARGE", "nodes")
    refused("""{"type":"string","description":"${"x".repeat(17_000)}"}""", "SCHEMA_TOO_LARGE", "bytes")
    println("schema grammar checks passed")
}
