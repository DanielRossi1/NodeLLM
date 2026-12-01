package nodellm.gateway

import com.google.gson.JsonObject
import java.io.File

/** Shared fixtures (tools/reasoning-split-fixtures.json) run by Kotlin here and by tools/reasoning_split_checks.mjs in the web layer. */
fun main() {
    val fixtures = ModelJson.parse(File("tools/reasoning-split-fixtures.json").readText()).asJsonArray
    for (element in fixtures) {
        val fixture: JsonObject = element.asJsonObject
        val name = fixture.get("name").asString
        val (answer, reasoning) = ToolTurnText.split(fixture.get("input").asString, fixture.get("prefilled").asBoolean)
        check(answer == fixture.get("answer").asString) { "answer differs: $name -> $answer" }
        check(reasoning == fixture.get("reasoning").takeUnless { it.isJsonNull }?.asString) { "reasoning differs: $name -> $reasoning" }
    }
    println("Reasoning split fixture checks passed: ${fixtures.size()} shared fixtures")
}
