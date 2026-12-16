package nodellm.gateway

import nodellm.core.ModelTool
import nodellm.core.NativeToolSchema

fun main() {
    val tool=ModelTool("read.text","Read text","path","Owned path",listOf("offset" to "Starting character"),setOf("offset"))
    check(tool.accepts(mapOf("path" to "a")))
    check(tool.accepts(mapOf("path" to "a","offset" to "0")))
    check(!tool.accepts(mapOf("offset" to "0")) && !tool.accepts(mapOf("path" to "a","project" to "other")))
    check(runCatching { tool.copy(optional=setOf("unknown")) }.isFailure)
    val schema=com.google.gson.JsonParser.parseString(NativeToolSchema.json(listOf(tool)).toString(Charsets.UTF_8)).asJsonArray.single().asJsonObject
        .getAsJsonObject("function").getAsJsonObject("parameters")
    check(schema.getAsJsonArray("required").map { it.asString }==listOf("path"))
    check(schema.getAsJsonObject("properties").has("offset") && !schema.get("additionalProperties").asBoolean)
    val parameters=nodellm.core.GenerationParameters(tools=listOf(tool),skillContext="Existing guide",personalInstructions="User preference")
    val instructed=ToolCallInstructions.apply(parameters)
    check(instructed.skillContext=="Existing guide\n\n"+ToolCallInstructions.CONTEXT && instructed.personalInstructions==parameters.personalInstructions && instructed.tools==parameters.tools)
    check(ToolCallInstructions.apply(parameters.copy(tools=emptyList()))==parameters.copy(tools=emptyList()))
    // Optional visual tools follow the default tools, whatever order the turn lists them in, so a chart turn only extends the shared tool prefix.
    val chart=ModelTool("chart.create","Create chart","data","Chart JSON")
    val names=com.google.gson.JsonParser.parseString(NativeToolSchema.json(listOf(chart,tool)).toString(Charsets.UTF_8)).asJsonArray
        .map { it.asJsonObject.getAsJsonObject("function").get("name").asString }
    check(names==listOf("read.text","chart.create")) { "chart.create is listed after the default tools: $names" }
    println("Tool schemas passed: declared optional offsets, legacy first reads, mandatory and unknown fields rejected, matching native JSON schema")
}
