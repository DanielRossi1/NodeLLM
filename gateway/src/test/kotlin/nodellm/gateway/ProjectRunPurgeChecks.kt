package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Gson
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import nodellm.core.*

private fun submitIn(f: ConversationFixture, user: Identity, project: String?, chat: String?): String =
    f.conversations.submit(user, GenerationRequest(listOf(ChatMessage("user", "Hello")), "fixture",
        GenerationParameters(64, 0.0, approvalMode = "auto_allowed")), if (project != null) listOf(ProjectWriteTool.NAME) else emptyList(),
        true, project, chat)["id"] as String
private fun listed(f: ConversationFixture, user: Identity): Set<String> =
    f.conversations.list(user).mapTo(mutableSetOf()) { Gson().toJsonTree(it).asJsonObject.get("id").asString }
private fun onDisk(root: File, id: String) = root.walkTopDown().any { it.name == "$id.json" }

/** Deleting a Work project removes the runs bound to it, like a chat; other chats, other users and active replies are safe. */
fun main() {
    val root = Files.createTempDirectory("project-run-purge").toFile()
    ConversationFixture(store = ConversationStore(root), projectTools = true).use { f ->
        val workspace = UserWorkspace()
        val routes = WorkspaceRoutes(workspace, runs = ConversationRunCleanup(f.conversations))
        fun create(title: String): String = JsonParser.parseString(routes.handle(f.first, "POST", "/api/projects", "application/json",
            """{"title":"$title"}""".toByteArray())!!.body).asJsonObject.get("id").asString
        val projectId = create("Work")
        val chatId = workspace.saveChat(f.first.userId, null, JsonObject().apply { addProperty("title", "Chat"); add("messages", JsonArray()) }).get("id").asString

        val inProject = submitIn(f, f.first, projectId, null)
        val inChat = submitIn(f, f.first, null, chatId)
        val plain = submitIn(f, f.first, null, null)
        val foreign = submitIn(f, f.other, projectId, null) // another user's run bound to the same project ID
        listOf(inProject, inChat, plain).forEach { id -> awaitConversationCheck { f.result(id)?.get("state")?.asString in ConversationRun.terminalStates } }
        awaitConversationCheck { f.result(foreign, f.other)?.get("state")?.asString in ConversationRun.terminalStates }
        check(root.walkTopDown().any { it.name == "$inProject.json" && it.readText().contains("\"project\":\"$projectId\"") }) { "run record lacks its project binding" }

        // Route level: a foreign or unknown project is not found and removes nothing.
        check(routes.handle(f.other, "DELETE", "/api/projects/$projectId", null, ByteArray(0))!!.status == 404) { "foreign project delete must be 404" }
        check(inProject in listed(f, f.first) && onDisk(root, inProject)) { "foreign delete touched the owner's runs" }

        // Deleting the project purges its run and keeps the chat run, the plain run and the other user's run.
        check(routes.handle(f.first, "DELETE", "/api/projects/$projectId", null, ByteArray(0))!!.status == 200) { "project delete" }
        check(!workspace.ownsProject(f.first.userId, projectId)) { "project still exists" }
        check(inProject !in listed(f, f.first) && !onDisk(root, inProject)) { "project run stayed on disk" }
        check(inChat in listed(f, f.first) && plain in listed(f, f.first) && onDisk(root, inChat)) { "unrelated runs of the owner were removed" }
        check(foreign in listed(f, f.other)) { "another user's run was removed with this project" }

        // A reply of the project still running refuses the delete: nothing is removed and the project is kept.
        val blockedProject = create("Busy")
        val release = AtomicBoolean(false)
        f.answer = { _, _ -> while (!release.get()) Thread.sleep(5); "42" }
        val busy = submitIn(f, f.first, blockedProject, null)
        val refused = routes.handle(f.first, "DELETE", "/api/projects/$blockedProject", null, ByteArray(0))!!
        check(refused.status == 409 && refused.body.contains("CHAT_RUN_ACTIVE") && workspace.ownsProject(f.first.userId, blockedProject)) { "active project reply was not refused: ${refused.status}" }
        check(busy in listed(f, f.first) && onDisk(root, busy)) { "refused delete removed the active run" }
        release.set(true)
        awaitConversationCheck { f.result(busy)?.get("state")?.asString in ConversationRun.terminalStates }
        check(routes.handle(f.first, "DELETE", "/api/projects/$blockedProject", null, ByteArray(0))!!.status == 200) { "project delete after the reply ended" }
        check(busy !in listed(f, f.first) && !onDisk(root, busy)) { "finished project run stayed on disk" }
    }
    println("ProjectRunPurgeChecks PASS")
}
