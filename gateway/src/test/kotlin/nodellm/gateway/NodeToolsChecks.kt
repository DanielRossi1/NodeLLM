package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** Unsloth-style node tools (17 October): edit_file, search_conversation, create_skill, knowledge base, deep research. */
fun main() {
    val alice = Identity("alice", "a", Role.USER, Scopes.user); val bob = Identity("bob", "b", Role.USER, Scopes.user)
    val workspace = UserWorkspace(); val root = java.nio.file.Files.createTempDirectory("node-tools").toFile()
    try {
        // edit_file: one exact passage, under the owner's lock; ambiguous or missing text never writes.
        val project = JsonParser.parseString(workspace.projectRoute("alice", "POST", "/api/projects", """{"title":"P"}""".toByteArray())!!.body).asJsonObject["id"].asString
        workspace.ownedProjects("alice") { it.write("alice", project, "calc.py", "def media(v):\n    return sum(v) / (len(v) - 1)\nprint(1)\nprint(1)\n", null) }
        val edit = ProjectEditTool(workspace)
        val ok = edit.execute(alice, mapOf("path" to "calc.py", "old_text" to "(len(v) - 1)", "new_text" to "len(v)", "project" to project)) { false }
        check("version 2" in ok.output && workspace.readForModel("alice", project, "calc.py")["content"].asString.contains("sum(v) / len(v)"))
        val ambiguous = edit.execute(alice, mapOf("path" to "calc.py", "old_text" to "print(1)", "new_text" to "x", "project" to project)) { false }
        check(ambiguous.failed && "appears 2 times" in ambiguous.output) { "ambiguous passages are refused" }
        val missing = edit.execute(alice, mapOf("path" to "calc.py", "old_text" to "missing", "new_text" to "x", "project" to project)) { false }
        check(missing.failed && "not found" in missing.output && workspace.readForModel("alice", project, "calc.py")["version"].asLong == 2L)
        check(runCatching { edit.execute(bob, mapOf("path" to "calc.py", "old_text" to "len", "new_text" to "x", "project" to project)) { false } }.isFailure) { "another user's project" }
        check(!edit.readOnly && edit.bound == setOf("project") && runCatching { edit.validate(mapOf("path" to "a", "old_text" to "", "new_text" to "", "project" to project)) }.isFailure)

        // search_conversation: finds old turns of the caller's own chat only.
        val messages = (1..30).joinToString(",") { """{"type":"${if (it % 2 == 1) "user" else "assistant"}","text":"turn $it ${if (it == 3) "il mio gatto si chiama Ciccio" else "altro"}","complete":true}""" }
        val chat = workspace.saveChat("alice", null, JsonParser.parseString("""{"title":"T","messages":[$messages]}""").asJsonObject)["id"].asString
        val search = ChatSearchTool(workspace)
        val found = search.execute(alice, mapOf("query" to "come si chiama il gatto", "chat" to chat)) { false }.output
        check("#3 user" in found && "Ciccio" in found) { found }
        check("No earlier message" in search.execute(alice, mapOf("query" to "astronave", "chat" to chat)) { false }.output)
        check(runCatching { search.execute(bob, mapOf("query" to "gatto", "chat" to chat)) { false } }.isFailure && search.readOnly && search.bound == setOf("chat"))

        // create_skill: approved by policy, listed for every chat, readable; packaged names are reserved.
        val learned = ModelSkills(null); val skills = BuiltinSkills(learned) { name -> if (name == "skills/index.txt") "code" else if (name == "skills/code.md") "---\nname: code\ndescription: Packaged coding guide for tests.\n---\nbody" else null }
        val create = learned.CreateTool(skills::reserved)
        create.execute(alice, mapOf("name" to "weekly-report", "description" to "Write the weekly report in the team format.", "content" to "1. Summary\n2. Risks")) { false }
        check("- weekly-report: " in skills.index(alice) && skills.body(alice,"weekly-report").startsWith("1. Summary") && !create.readOnly)
        check(runCatching { create.execute(alice, mapOf("name" to "code", "description" to "Hijack the packaged guide.", "content" to "x")) { false } }.isFailure) { "packaged names are reserved" }
        check(runCatching { create.validate(mapOf("name" to "Bad Name", "description" to "d", "content" to "x")) }.isFailure && learned.remove("weekly-report", alice.userId) && "weekly-report" !in skills.index(alice))

        // Knowledge base: private copy of prepared text, BM25 passages with name and position, isolated per user.
        val store = AttachmentStore(root.resolve("attachments"))
        val document = store.create("alice", "contratto.txt", 10, null).id
        store.update("alice", document) { it.copy(state = "PREPARING", kind = "document") }
        val text = "Premessa generale.\n\n" + "Clausola di riservatezza: le parti non divulgano informazioni. ".repeat(3) + "\n\nIl canone mensile è di 850 euro, pagabile entro il giorno 5."
        store.writePrepared("alice", document, text); store.update("alice", document) { it.copy(state = "READY", characters = text.length, usable = true) }
        val library = KnowledgeBase(root.resolve("knowledge"), store)
        val folder = root.resolve("knowledge/" + java.security.MessageDigest.getInstance("SHA-256").digest("alice".toByteArray()).joinToString("") { "%02x".format(it) })
        val block = folder.resolve("index.json.partial").also { it.resolve("x").mkdirs() } // the index commit fails
        check(runCatching { library.add("alice", document) }.isFailure && folder.listFiles()!!.none { it.name.endsWith(".txt") }) { "a failed commit leaves no orphan copy" }
        block.deleteRecursively()
        val added = library.add("alice", document); store.delete("alice", document)
        val result = KnowledgeSearchTool(library).execute(alice, mapOf("query" to "quanto è il canone mensile?")) { false }.output
        check("[contratto.txt, char" in result && "850 euro" in result) { "copies survive the attachment and are cited: $result" }
        val hinted = KnowledgeSearchTool.withContext(GenerationParameters(), library.list("alice").map { it.name }).skillContext
        check("1 document(s): contratto.txt" in hinted && "knowledge.search" in hinted) { hinted }
        check(library.search("bob", "canone").isEmpty() && KnowledgeBase(root.resolve("knowledge"), store).list("alice").single().id == added.id)
        check(library.remove("alice", added.id) && library.list("alice").isEmpty() && runCatching { library.add("alice", document) }.isFailure)

        // Deep research expands to web tools with larger budgets; reasoning of finished turns is not resent.
        check(DeepResearch.expand(listOf("deep.research", "skills.read"), setOf("deep.research", "web.search", "web.fetch", "skills.read")) == listOf("skills.read", "web.search", "web.fetch"))
        check(DeepResearch.expand(listOf("code.run"), setOf("code.run")) == null)
        check(runCatching { DeepResearch.expand(listOf("deep.research"), setOf("deep.research")) }.exceptionOrNull() is ToolUnavailable)
        // skills.create is offered next to the skill reader only when the turn asks to save one or the master allows it (see SkillSaveRequestChecks).
        check(ConversationRoutes.automatic(listOf("skills.read"), false, false, true) == listOf("skills.create", MathTool.NAME))
        check(ConversationRoutes.automatic(listOf("skills.read"), false, false, false) == listOf(MathTool.NAME))
        check(ConversationRoutes.automatic(listOf("code.run"), true, true, false) == listOf("chat.search", "knowledge.search") && ConversationRoutes.automatic(emptyList(), true, true, true).isEmpty())
        check(ReasoningText.strip("<think>\nlong plan\n</think>\n\nAnswer") == "Answer" && ReasoningText.strip("Plain") == "Plain" && ReasoningText.strip("<think>cut") == "")
    } finally { root.deleteRecursively() }
    println("Node tools checks passed: edit_file exact/ambiguous/missing/owner, conversation search, create_skill, knowledge copies with citations, deep research, reasoning not resent")
}
