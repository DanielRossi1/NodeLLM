package nodellm.gateway

import com.google.gson.JsonParser
import java.io.File

fun main() {
    val tests = JsonParser.parseString(File("test-fixtures/root-object-closure.json").readText()).asJsonArray
    for (item in tests) {
        val test = item.asJsonObject; val source = test["source"].asString
        val recovered = VisualJsonInput.normalize(source)
        check((recovered != null) == test["recover"].asBoolean) { test["id"] }
        if (recovered != null) {
            check(recovered == source + "}")
            if (test.has("visualKind")) check(VisualPresentation.hasShape("```diagram\n$source\n```", "diagram"))
        }
    }
    println("Root-object closure passed: ${tests.size()} shared cases, strict root-only completion, no invented values/ids/quotes or inner structures")
}
