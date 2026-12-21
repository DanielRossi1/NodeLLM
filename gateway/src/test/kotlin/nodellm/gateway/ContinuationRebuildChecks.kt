package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File
import java.util.UUID

private fun turn(type: String, text: String, complete: Boolean? = null) = JsonObject().apply {
    addProperty("type", type); addProperty("text", text); complete?.let { addProperty("complete", it) } }

fun main() {
    // Pure rebuild: the exchange before the current message; incomplete answers and reasoning never re-enter the context.
    val saved = listOf(turn("user", "Earlier question"), turn("assistant", "<think>private</think>Earlier answer", true),
        turn("user", "Again?"), turn("assistant", "", false))
    check(ContinuationHistory.earlier(saved, "Again?")!!.map { it.content } == listOf("Earlier question", "Earlier answer"))
    check(ContinuationHistory.earlier(saved, "Not the last message") == null)
    val long = (0 until 80).flatMap { listOf(turn("user", "Question $it"), turn("assistant", "Answer $it", true)) } + turn("user", "Again?")
    val window = ContinuationHistory.earlier(long, "Again?")!!
    check(window.size <= ContinuationHistory.MAXIMUM_EARLIER_MESSAGES && window.first().role == "user" && window.last().content == "Answer 79")
    val oversized = listOf(turn("user", "x".repeat(20_000)), turn("assistant", "y".repeat(20_000), true), turn("user", "Again?"))
    check(ContinuationHistory.earlier(oversized, "Again?")!!.isEmpty()) // The newest answer fits; the older user turn would exceed the window.

    val fixture = ConversationFixture()
    fixture.use { f ->
        val storage = UserWorkspace(File("build/continuation-rebuild/workspace").apply { deleteRecursively(); mkdirs() })
        val user = f.first.userId
        storage.updateProfile(user, JsonObject().apply { addProperty("historyEnabled", true) })
        fun chatWith(vararg messages: JsonObject) = storage.saveChat(user, null, JsonObject().apply {
            addProperty("title", "Old chat"); add("messages", JsonArray().apply { messages.forEach { add(it) } }) }).get("id").asString
        val chat = chatWith(turn("user", "First question"), turn("assistant", "First answer", true), turn("user", "Again?"), turn("assistant", "", false))
        val lastIsAnswer = chatWith(turn("user", "First question"), turn("assistant", "First answer", true))
        val routes = ConversationRoutes(f.conversations, WorkspaceRoutes(storage))
        val evicted = UUID.randomUUID().toString() // Never retained: the same as a journal evicted from the 100-run store.
        fun post(body: String) = routes.handle(f.first, "POST", "/api/conversations/runs", "application/json", body.toByteArray())!!
        fun body(previous: Any, chatId: String?) = """{"previousRun":$previous,${chatId?.let { "\"chat\":\"$it\"," } ?: ""}""" +
            """"messages":[{"role":"user","content":"Again?"}],"tools":[],"parameters":{"maximumTokens":32}}"""

        // Evicted journal with the saved chat: 202, and the model receives the chat's earlier turns (tool turns are not replayed).
        val rebuilt = post(body("\"$evicted\"", chat))
        check(rebuilt.status == 202) { "Expected 202, got ${rebuilt.status}: ${rebuilt.body}" }
        val id = JsonInput.objectFrom(rebuilt.body.toByteArray()).get("id").asString
        check(f.terminal(id).get("state").asString == "COMPLETED")
        val texts = f.turns.first { turn -> turn.first.any { it.content == "First question" } }.first.map { it.content }
        check(texts.indexOf("First question") in 0 until texts.indexOf("First answer") && texts.indexOf("First answer") < texts.indexOf("Again?"))

        // Regression: a message with an attachment is inlined before the rebuild, but the saved chat holds the typed text. Still 202, not 409.
        val inlining = ConversationRoutes(f.conversations, WorkspaceRoutes(storage),
            expand = { _, request -> request.copy(messages = request.messages.map { it.copy(content = it.content + "\n\n[attached document text]") }) })
        val withDocument = inlining.handle(f.first, "POST", "/api/conversations/runs", "application/json", body("\"$evicted\"", chat).toByteArray())!!
        check(withDocument.status == 202) { "Expected 202 with an attachment, got ${withDocument.status}: ${withDocument.body}" }
        val documentId = JsonInput.objectFrom(withDocument.body.toByteArray()).get("id").asString
        f.terminal(documentId)
        check(f.turns.last().first.any { it.content == "First answer" } && f.turns.last().first.last().content.endsWith("[attached document text]"))

        // An attachment the node cannot give the model says why (for example no vision projector), instead of a generic 400.
        val refusing = ConversationRoutes(f.conversations, WorkspaceRoutes(storage),
            expand = { _, _ -> throw IllegalArgumentException("Attachment \u00abphoto.png\u00bb cannot be used: The loaded model has no vision projector associated.") })
        val noProjector = refusing.handle(f.first, "POST", "/api/conversations/runs", "application/json", body("\"$evicted\"", chat).toByteArray())!!
        check(noProjector.status == 400 && noProjector.body.contains("ATTACHMENT_UNAVAILABLE") && noProjector.body.contains("no vision projector")) { "${noProjector.status} ${noProjector.body}" }

        // Evicted journal and a chat that does not end with the request: typed expiry, not a malformed request.
        for (chatId in listOf(lastIsAnswer, UUID.randomUUID().toString(), null)) {
            val expired = post(body("\"$evicted\"", chatId))
            check(expired.status == 409 && JsonInput.objectFrom(expired.body.toByteArray()).get("code").asString == "CONTINUATION_EXPIRED") {
                "Expected 409 CONTINUATION_EXPIRED for chat $chatId, got ${expired.status}: ${expired.body}" }
        }
        // Malformed input stays 400, and a new (non-continuation) request with a foreign or missing chat is still refused.
        check(post(body("5", chat)).status == 400)
        check(post(body("\"$evicted\"", chat).replace("\"Again?\"", "5")).status == 400)
        val foreign = post("""{"chat":"${UUID.randomUUID()}","messages":[{"role":"user","content":"Hi"}],"tools":["code.run"]}""")
        check(foreign.status == 400 && JsonInput.objectFrom(foreign.body.toByteArray()).get("code").asString == "INVALID_CONVERSATION")
    }
    println("Continuation rebuild checks passed: evicted journal rebuilt from the saved chat (202), typed expiry (409), malformed input (400)")
}
