package nodellm.gateway

import java.io.File

/**
 * The model-facing descriptions of web.search, web.fetch and user.ask equal the proposed schemas in tools/tool-choice-cases.json,
 * the eval's copy, so the eval measures the wording the app sends and the two cannot drift.
 */
fun main() {
    val file = File("tools/tool-choice-cases.json")
    check(file.isFile) { "run from the repository root: ${file.path} is missing" }
    val proposed = ModelJson.parse(file.readText()).asJsonObject.getAsJsonObject("schemas").getAsJsonObject("proposed")
    fun expected(name: String): String = proposed.getAsJsonObject(name).get("description").asString
    check(ModelToolCatalog.description("web.search") == expected("web.search")) { "web.search description differs from the proposed schema" }
    val search = ModelToolCatalog.description("web.search").orEmpty()
    check("Do not use it for greetings, arithmetic or stable general knowledge." in search && "If unsure whether a fact is current, search." in search) { "web.search negative and tie-breaker sentences" }
    check("definitions" !in search) { "the shortened negative sentence drops definitions" }
    check(ModelToolCatalog.description("web.fetch") == expected("web.fetch")) { "web.fetch description differs from the proposed schema" }
    check(nodellm.gateway.UserQuestion.schema.description == expected("user.ask")) { "user.ask description differs from the proposed schema" }
    println("Tool choice schema checks passed: web.search, web.fetch and user.ask descriptions equal tools/tool-choice-cases.json schemas.proposed")
}
