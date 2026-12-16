package nodellm.gateway

import nodellm.core.*

/**
 * F-M1 regression: a path run of a project file is approved on {project, path}, but the sandbox receives the file as it is
 * when the run executes. The approval record carries the digest of the source approved; a file rewritten after approval is
 * refused at execution with an actionable message, and nothing reaches the sandbox.
 */
fun main() {
    val code = ToolDefinition(CodeRunTool.NAME, "Code", true, "")
    val workspace = UserWorkspace()
    val project = advProject(workspace, advAlice.userId)
    workspace.ownedProjects(advAlice.userId) { it.write(advAlice.userId, project, "run.py", "print('approved')\n", null) }

    // Control: the file that was approved runs, and the approval record names the source digest.
    val controlExecutor = RecordingExecutor(listOf(code))
    ToolBroker(ToolPolicy(mapOf(code.id to Decision.ASK)), controlExecutor, { true }, projects = workspace).use { broker ->
        val id = broker.submit(advAlice, code.id, mapOf("project" to project, "path" to "run.py"))["id"] as String
        val card = broker.pending(advMaster, Channel.NATIVE).single { it["id"] == id }
        val digest = card["sourceDigest"] as? String
        check(digest != null && digest.matches(Regex("[0-9a-f]{64}"))) { "approval record shows the SHA-256 of the approved source: $digest" }
        broker.approve(advMaster, Channel.NATIVE, id, true)
        check(awaitRun(broker, advAlice, id) == "COMPLETED") { "unchanged file runs after approval" }
        check(controlExecutor.calls.single().second["code"] == "print('approved')\n") { "the approved text reaches the sandbox" }
    }

    // The bug: the file is rewritten after the approval card was shown. The sandbox must not receive the new text.
    val executor = RecordingExecutor(listOf(code))
    ToolBroker(ToolPolicy(mapOf(code.id to Decision.ASK)), executor, { true }, projects = workspace).use { broker ->
        val id = broker.submit(advAlice, code.id, mapOf("project" to project, "path" to "run.py"))["id"] as String
        workspace.ownedProjects(advAlice.userId) { it.write(advAlice.userId, project, "run.py", "import os\nprint('changed')\n", null) }
        broker.approve(advMaster, Channel.NATIVE, id, true)
        check(awaitRun(broker, advAlice, id) == "FAILED") { "a file changed after approval is refused" }
        val message = broker.result(advAlice, id)?.get("error") as? String
        check(message != null && "changed after approval" in message && "ask again" in message) { "actionable refusal: $message" }
        check(executor.calls.isEmpty()) { "the changed source never reaches the sandbox: ${executor.calls.map { it.second["code"] }}" }
    }
    println("Code run approval binding passed: approval shows the source digest; a file changed after approval is refused before the sandbox")
}
