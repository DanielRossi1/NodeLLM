package nodellm.gateway

import nodellm.core.*

// Regression: the phone must learn which arguments the server bound itself, so Allow and Undo ignore exactly those.
fun main() {
    val client = Identity("client", "key", Role.USER, Scopes.user)
    val write = ToolRun(client, ProjectWriteTool.NAME, mapOf("project" to "p1", "path" to "a.md", "content" to "x"), 1000,
        bound = setOf("project") + ProjectBase.boundNames(ProjectWriteTool.NAME))
    check(write.view()["bound"] == listOf("baseSha", "project")) { "write bound: ${write.view()["bound"]}" }
    check(ProjectBase.boundNames(ProjectDeleteTool.NAME) == setOf(ProjectBase.BASE_SHA)) { "delete must carry the base token" }
    check(ProjectBase.boundNames(ProjectMoveTool.NAME) == setOf(ProjectBase.BASE_SHA)) { "move must carry the base token" }
    check(ProjectBase.boundNames("web.search").isEmpty()) { "node tools without project binding bind nothing" }
    check(ToolRun(client, "web.search", mapOf("query" to "q"), 1000).view()["bound"] == emptyList<String>()) { "unbound run lists no names" }
    val read = ToolRun(client, ProjectWriteTool.READ, mapOf("project" to "p1", "path" to "a.md"), 1000, bound = setOf("project"))
    check(read.view()["bound"] == listOf("project")) { "read bound: ${read.view()["bound"]}" }
    println("Tool bound checks passed: views list server-bound argument names; base token is bound for project writes")
}
