package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** Regressions from the user's own chats (17 October, read on request): each failure seen on the phone, now handled. */
fun main() {
    // 1. MiniCPM wrote a sentence before its call and the raw XML was shown as the answer.
    val prose = "I'll compute the points first.\n<function name=\"python.execute\"><param name=\"code\"><![CDATA[print(2*3+1)]]></param></function>"
    check(MiniCpmToolParser.parse(prose).calls.single().arguments["code"] == "print(2*3+1)")
    val fenced = "Example:\n```xml\n<function name=\"python.execute\"><param name=\"code\">x</param></function>\n```"
    // Calls inside fences are parsed (contract: fence markers are layout); the approval and sandbox still gate execution.
    check(MiniCpmToolParser.parse(fenced).calls.single().arguments["code"] == "x") { "a complete call inside a code fence is parsed" }
    // A truncated call is refused as a protocol error, never shown as the answer or executed.
    check(runCatching { MiniCpmToolParser.parse("Use it like this:\n<function name=\"x\">broken") }.exceptionOrNull() is ToolProtocolError)

    // 2. "/workspace" was retried three times: the error now lists the real files.
    val workspace = UserWorkspace()
    val project = JsonParser.parseString(workspace.projectRoute("u", "POST", "/api/projects", """{"title":"P"}""".toByteArray())!!.body).asJsonObject["id"].asString
    workspace.ownedProjects("u") { it.write("u", project, "fft.py", "print(1)", null) }
    val identity = Identity("u", "c", Role.USER, Scopes.user)
    for (path in listOf("/workspace", "missing.py")) {
        val message = runCatching { ProjectWriteTool.read(workspace, identity, mapOf("path" to path, "project" to project)) }.exceptionOrNull()?.message ?: ""
        check("Existing files: fft.py" in message) { message }
    }

    // 3. A repeated identical call ended the run ("Repeated call: the loop was stopped"); now the model answers.
    ConversationFixture().use { fixture ->
        fixture.answer = { messages, parameters -> if (parameters.tools.isEmpty()) "Answer from the first result."
            else "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(6 * 7)</param></function>" }
        val run = fixture.terminal(fixture.submit(tokens = 512))
        check(run["state"].asString == "COMPLETED" && run["output"].asString == "Answer from the first result." && fixture.executions.get() == 1) { run.toString() }
    }
    println("Chat audit checks passed: prose before MiniCPM calls, fenced calls parsed, real file names in path errors, repeated calls answered")
}
