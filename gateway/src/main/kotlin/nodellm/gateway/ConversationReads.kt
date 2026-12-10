package nodellm.gateway

import nodellm.core.*

/** Read-only views of retained conversations: earlier turns and typed URLs, without the engine lock held during disk reads. */
/** Earlier turns without their reasoning: kept inside one run between tool calls, dropped when a new user turn starts. */
fun ConversationEngine.previous(identity: Identity, id: String, images: AttachmentImages? = null): List<ChatMessage> = transcript(identity, id, images).map { message ->
    if (message.role == "assistant") message.copy(content = ReasoningText.strip(message.content)) else message }
/** URLs the user typed in an earlier run: a continuation keeps the trust those messages gave, and nothing else. */
fun ConversationEngine.typedUrls(identity: Identity, id: String): Set<String> = synchronized(lock) {
    if (!eligible(identity)) throw ToolDenied()
    runs[id]?.takeIf { it.identity.userId == identity.userId }?.let { return@synchronized it.typedUrls }
    store.read(identity.userId, id)?.get("typedUrls")?.takeIf { it.isJsonArray }?.asJsonArray?.mapTo(mutableSetOf()) { it.asString }
        ?: emptySet()
}
/** Facts of an earlier run for the claim check of its continuation; empty when that run kept none (see [RunFacts.parse]). */
internal fun ConversationEngine.facts(identity: Identity, id: String): RunFacts = synchronized(lock) {
    if (!eligible(identity)) throw ToolDenied()
    runs[id]?.takeIf { it.identity.userId == identity.userId }?.let { return@synchronized RunFacts.of(it.progress) }
    RunFacts.parse(store.read(identity.userId, id)?.get("facts")?.takeIf { it.isJsonObject }?.asJsonObject)
}
internal fun ConversationEngine.transcript(identity: Identity, id: String, images: AttachmentImages? = null): List<ChatMessage> = synchronized(lock) {
    if (!eligible(identity)) throw ToolDenied()
    runs[id]?.takeIf { it.identity.userId == identity.userId }?.let {
        require(it.shownState() == "COMPLETED") { "Wait for the conversation to finish" }
        return@synchronized it.shownTranscript().map { message -> images?.usable(message) ?: message }
    }
    val data = store.read(identity.userId, id) ?: throw ConversationExpired()
    require(data.get("state").asString == "COMPLETED") { "Wait for the conversation to finish" }
    // Journals written before 23 November may carry a stored "tail": it is ignored, turns render their tail at prompt time.
    data.getAsJsonArray("transcript").map { entry -> val message = entry.asJsonObject
        val ids = message.getAsJsonArray("images")?.map { it.asJsonObject.get("id").asString }.orEmpty()
        ChatMessage(message.get("role").asString, message.get("content").asString, message.get("toolCallId")?.asString, message.get("name")?.asString)
            .let { restored -> if (images == null || ids.isEmpty()) restored else images.restore(identity.userId, restored, ids) } }
}
