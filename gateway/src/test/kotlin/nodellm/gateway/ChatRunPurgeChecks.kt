package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.io.File
import java.nio.file.Files
import java.util.UUID
import nodellm.core.*

private fun submitBound(f: ConversationFixture, user: Identity, chat: String?): String =
    f.conversations.submit(user, GenerationRequest(listOf(ChatMessage("user", "Calculate 6 * 7 using JavaScript")), "fixture",
        GenerationParameters(64, 0.0, approvalMode = "auto_allowed")), listOf("code.run"), true, null, chat)["id"] as String
private fun ids(list: List<Any>) = list.map { Gson().toJsonTree(it).asJsonObject.get("id").asString }.toSet()
private fun onDisk(root: File, id: String) = root.walkTopDown().any { it.name == "$id.json" }

fun main() {
    val root = Files.createTempDirectory("chat-run-purge").toFile()
    ConversationFixture(store = ConversationStore(root)).use { f ->
        val cleanup = ConversationRunCleanup(f.conversations)
        val chatA = UUID.randomUUID().toString(); val chatB = UUID.randomUUID().toString()
        val inA = submitBound(f, f.first, chatA); val inB = submitBound(f, f.first, chatB)
        val legacy = submitBound(f, f.first, null) // unbound record, referenced only by chat A's messages
        val foreign = submitBound(f, f.other, chatA) // another user with the same chat ID
        listOf(inA, inB, legacy).forEach { f.terminal(it) }; f.terminal(foreign, f.other)
        check(ids(f.conversations.list(f.first)) == setOf(inA, inB, legacy))
        check(root.walkTopDown().any { it.name == "$inA.json" && it.readText().contains("\"chat\":\"$chatA\"") }) { "run record lacks its chat binding" }

        // Refused while a reply of the chat runs: nothing is removed and the chat is kept.
        f.execution = { _, cancelled -> while (!cancelled()) Thread.sleep(5); ToolExecution("stopped") }
        val blocking = submitBound(f, f.first, chatB)
        var deleted = false
        val refusal = runCatching { cleanup.deleteOwner(f.first.userId, RunOwner.CHAT, chatB, emptySet(), {}) { deleted = true; true } }.exceptionOrNull()
        check(refusal is ChatRunsActive && !deleted) { "active run must refuse the chat delete" }
        check(ids(f.conversations.list(f.first)).contains(blocking)) { "refused delete removed a run" }
        f.conversations.cancel(f.first, blocking); f.terminal(blocking)
        f.execution = { _, _ -> ToolExecution("42") }

        // Deleting chat A removes its bound run and the legacy run its messages reference; B and the other user stay.
        check(cleanup.deleteOwner(f.first.userId, RunOwner.CHAT, chatA, setOf(legacy), {}) { deleted = true; true } && deleted)
        check(ids(f.conversations.list(f.first)) == setOf(inB, blocking)) { "chat A runs not removed from the list" }
        check(!onDisk(root, inA) && !onDisk(root, legacy)) { "chat A run files remain on disk" }
        check(onDisk(root, inB) && ids(f.conversations.list(f.other)) == setOf(foreign)) { "other chat or other user lost runs" }
        check(root.walkTopDown().filter { it.name == "retention.index" }.all { !it.readText().let { text -> text.contains(inA) || text.contains(legacy) } })
        check(root.walkTopDown().none { it.name == "purge.intent" }) { "completed purge left its intent record" }

        // Route level: DELETE /api/chats/<id> removes the chat and its runs; an active reply answers 409 and keeps the chat.
        val workspace = UserWorkspace()
        val routes = WorkspaceRoutes(workspace, runs = cleanup)
        val row = { type: String, extra: (JsonObject) -> Unit -> JsonObject().apply { addProperty("type", type); addProperty("text", "t"); extra(this) } }
        val messages = com.google.gson.JsonArray().apply {
            add(row("user") {}); add(row("assistant") { it.addProperty("runId", inB); it.addProperty("complete", true) })
        }
        val chat = workspace.saveChat(f.first.userId, null, JsonObject().apply { addProperty("title", "Route"); add("messages", messages) }).get("id").asString
        // The tool blocks on the latch, so the reply stays running until the refusal is asserted (no timing race).
        val release = java.util.concurrent.CountDownLatch(1)
        f.execution = { _, cancelled -> while (release.count > 0 && !cancelled()) release.await(5, java.util.concurrent.TimeUnit.MILLISECONDS); ToolExecution("42") }
        val busy = submitBound(f, f.first, chat)
        val refused = routes.handle(f.first, "DELETE", "/api/chats/$chat", null, ByteArray(0))!!
        check(refused.status == 409 && workspace.chat(f.first.userId, chat) != null) { "active chat delete was not refused" }
        release.countDown()
        f.conversations.cancel(f.first, busy); f.terminal(busy)
        // A terminal run may still be held by its worker until the tool returns; wait for the engine to release it.
        awaitConversationCheck { !f.conversations.busyFor(f.first.userId) }
        check(routes.handle(f.first, "DELETE", "/api/chats/$chat", null, ByteArray(0))!!.status == 200)
        check(workspace.chat(f.first.userId, chat) == null && !ids(f.conversations.list(f.first)).contains(inB)) { "route delete kept chat or run" }

        // A refused chat delete (a sibling record is damaged) purges nothing: the precheck runs before the runs are purged.
        val raceRoot = Files.createTempDirectory("chat-race-purge").toFile()
        val raceStore = UserWorkspace(raceRoot)
        val raceChat = raceStore.createPaged(f.first.userId, "Race").get("id").asString
        val raceSibling = raceStore.createPaged(f.first.userId, "Race sibling").get("id").asString
        val raceRun = submitBound(f, f.first, raceChat); f.terminal(raceRun)
        raceRoot.walkTopDown().first { it.name == "$raceSibling.meta.json" }.writeText("not json")
        val raceRefusal = runCatching { cleanup.deleteOwner(f.first.userId, RunOwner.CHAT, raceChat, emptySet(),
            { raceStore.requireDeletable(f.first.userId, raceChat) }) { raceStore.delete(f.first.userId, raceChat) } }.exceptionOrNull()
        check(raceRefusal is WorkspaceUnreadable) { "the delete is refused once a record is damaged: $raceRefusal" }
        check(ids(f.conversations.list(f.first)).contains(raceRun)) { "a refused chat delete purged its replies" }
        check(raceStore.chat(f.first.userId, raceChat) != null) { "a refused chat is kept" }

        // A family delete refused by an active reply in a later member removes nothing: every member is checked before the first delete.
        val familyFirst = workspace.createPaged(f.first.userId, "Family").get("id").asString
        val familySeed = workspace.appendRows(f.first.userId, familyFirst, workspace.chat(f.first.userId, familyFirst)!!.get("version").asLong,
            listOf(row("user") {}, row("assistant") {}))
        val familyBranch = workspace.fork(f.first.userId, familyFirst, familySeed.get("version").asLong, 0, "edit", "Branch").get("id").asString
        val familyRelease = java.util.concurrent.CountDownLatch(1)
        f.execution = { _, cancelled -> while (familyRelease.count > 0 && !cancelled()) familyRelease.await(5, java.util.concurrent.TimeUnit.MILLISECONDS); ToolExecution("42") }
        val familyBusy = submitBound(f, f.first, familyBranch)
        val familyRefused = routes.handle(f.first, "DELETE", "/api/chats/$familyFirst/family", null, ByteArray(0))!!
        check(familyRefused.status == 409 && workspace.chat(f.first.userId, familyFirst) != null && workspace.chat(f.first.userId, familyBranch) != null) {
            "a family delete refused by an active reply removed a member: ${familyRefused.status} ${familyRefused.body}"
        }
        familyRelease.countDown()
        f.conversations.cancel(f.first, familyBusy); f.terminal(familyBusy)
        awaitConversationCheck { !f.conversations.busyFor(f.first.userId) }
        f.execution = { _, _ -> ToolExecution("42") }

        // Bulk deletes stay separate: DELETE /api/chats keeps projects, DELETE /api/projects keeps chats.
        val more = listOf(UUID.randomUUID().toString(), UUID.randomUUID().toString()).map { id ->
            workspace.saveChat(f.first.userId, null, JsonObject().apply { addProperty("title", "Bulk $id"); add("messages", com.google.gson.JsonArray().apply { add(row("user") {}) }) }).get("id").asString
        }
        val projectReply = routes.handle(f.first, "POST", "/api/projects", "application/json", """{"title":"KeepWithChats"}""".toByteArray())!!
        check(projectReply.status == 201) { projectReply.body }
        val projectId = com.google.gson.JsonParser.parseString(projectReply.body).asJsonObject.get("id").asString
        val chatsReply = routes.handle(f.first, "DELETE", "/api/chats", null, ByteArray(0))!!
        check(chatsReply.status == 200 && workspace.list(f.first.userId).isEmpty()) { "bulk chat delete left chats: ${chatsReply.body}" }
        check(workspace.ownsProject(f.first.userId, projectId)) { "bulk chat delete removed the project" }
        val keptChat = workspace.saveChat(f.first.userId, null, JsonObject().apply { addProperty("title", "AfterProjects"); add("messages", com.google.gson.JsonArray().apply { add(row("user") {}) }) }).get("id").asString
        val projectsReply = routes.handle(f.first, "DELETE", "/api/projects", null, ByteArray(0))!!
        check(projectsReply.status == 200 && !workspace.ownsProject(f.first.userId, projectId)) { "bulk project delete kept the project: ${projectsReply.body}" }
        check(workspace.chat(f.first.userId, keptChat) != null) { "bulk project delete removed a chat" }
    }
    println("ChatRunPurgeChecks PASS")
}
