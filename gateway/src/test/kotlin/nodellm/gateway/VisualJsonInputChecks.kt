package nodellm.gateway

import com.google.gson.JsonParser
import java.io.File

fun main() {
    val tests = JsonParser.parseString(File("test-fixtures/visual-json-syntax.json").readText()).asJsonArray
    for (item in tests) {
        val test = item.asJsonObject
        val source = test["source"].asString
        val normalized = VisualJsonInput.normalize(source)
        check((normalized != null) == test["accepted"].asBoolean) { test["id"] }
        if (normalized != null) {
            check(JsonParser.parseString(normalized) == test["value"]) { test["id"] }
            check((normalized != source) == test["recovered"].asBoolean) { test["id"] }
        }
        if (test.has("kind")) {
            val kind = test["kind"].asString
            check(VisualPresentation.hasShape("```$kind\n$source\n```", kind) == test["accepted"].asBoolean) { test["id"] }
        }
    }
    for (index in 0 until 2000) {
        val original = """{"n":$index,"values":[$index,null],"name":"literal \\\" {,} <script>"}"""
        val damaged = original.replace(",\"values\"", " \"values\"")
        check(VisualJsonInput.objectFrom(damaged) == JsonParser.parseString(original))
    }
    // Visual validation must not change the unrelated public API parser's existing behavior.
    check(runCatching { JsonInput.objectFrom("{legacy:1}".toByteArray()) }.isFailure) { "HTTP bodies are strict" }
    check(ModelJson.parse("{legacy:1}").asJsonObject.has("legacy")) { "Model-produced JSON stays lenient" }
    println("Visual JSON syntax passed: ${tests.size()} shared fixtures and 2000 repairs; strict lexical parity, UTF-8/depth/repair caps, literal data, HTTP strict, model lenient")
}
