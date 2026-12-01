package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.io.File

fun main() {
    val gson=Gson()
    fun row()=gson.fromJson("""{"type":"tool","text":"Python","complete":true,"toolDetails":{"name":"python.execute","arguments":{"code":"print(42)"},"state":"COMPLETED","approval":"AUTHORIZED","startedAt":1000,"endedAt":1300,"output":"42","sources":[{"title":"Source","url":"https://example.com"}]}}""",JsonObject::class.java)
    WorkspaceMessage.validate(row())
    val reasoning=gson.fromJson("""{"type":"assistant","text":"42","reasoning":"display only","reasoningTruncated":false}""",JsonObject::class.java)
    WorkspaceMessage.validate(reasoning)
    check(runCatching { WorkspaceMessage.validate(reasoning.deepCopy().apply { addProperty("type","user") }) }.isFailure)
    check(runCatching { WorkspaceMessage.validate(reasoning.deepCopy().apply { addProperty("reasoning","r".repeat(24000)) }) }.isFailure)
    check(runCatching { WorkspaceMessage.validate(reasoning.deepCopy().apply { addProperty("reasoningTruncated","true") }) }.isFailure)
    val mutations=listOf<(JsonObject)->Unit>(
        { it.addProperty("type","user") },
        { it.getAsJsonObject("toolDetails").addProperty("approval","ALLOW_FOREVER") },
        { it.getAsJsonObject("toolDetails").addProperty("startedAt",1.5) },
        { it.getAsJsonObject("toolDetails").addProperty("endedAt",999) },
        { it.getAsJsonObject("toolDetails").addProperty("execute",true) },
        { it.getAsJsonObject("toolDetails").addProperty("output","x".repeat(32769)) },
        { it.getAsJsonObject("toolDetails").getAsJsonObject("arguments").addProperty("code","🚀".repeat(10000)) },
        { it.getAsJsonObject("toolDetails").getAsJsonArray("sources")[0].asJsonObject.addProperty("script","execute") }
    )
    mutations.forEach { mutate -> check(runCatching { WorkspaceMessage.validate(row().apply(mutate)) }.isFailure) }
    val root=File("build/tool-cards/workspace-test").apply { deleteRecursively();mkdirs() }
    val store=UserWorkspace(root)
    var header=store.createPaged("anna","Tool display");val id=header.get("id").asString
    header=store.appendRows("anna",id,header.get("version").asLong,listOf(gson.fromJson("""{"type":"user","text":"Calculate"}""",JsonObject::class.java),row(),gson.fromJson("""{"type":"assistant","text":"42","complete":true}""",JsonObject::class.java)))
    val reasonChat=store.saveChat("anna",null,JsonObject().apply { addProperty("title","Reasoning");add("messages",com.google.gson.JsonArray().apply { add(reasoning) }) }).get("id").asString
    check(UserWorkspace(root).chat("anna",reasonChat)?.getAsJsonArray("messages")?.get(0)?.asJsonObject==reasoning)
    val restored=UserWorkspace(root);check(restored.rows("anna",id,1).getAsJsonArray("messages")[0].asJsonObject==row())
    check(runCatching { restored.rows("bruno",id,1) }.isFailure)
    val branch=restored.fork("anna",id,header.get("version").asLong,2,"regenerate",null)
    check(restored.rows("anna",branch.get("id").asString,0).getAsJsonArray("messages").size()==1) // Tool effects beyond the selected user are not copied or executed.
    root.deleteRecursively();println("Workspace tool checks passed: strict bounded display schema, restart, isolation and branch boundary")
}
