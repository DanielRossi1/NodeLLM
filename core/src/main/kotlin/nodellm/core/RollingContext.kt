package nodellm.core

/** Counts refer to the exact rendered prompt, including server instructions and tool schemas. [shortenedMessages] counts tool results cut to excerpts. */
data class ContextWindow(val contextSize: Int, val promptTokensBefore: Int, val promptTokensAfter: Int,
                         val reservedOutputTokens: Int, val removedMessages: Int, val removedTurns: Int,
                         val transportRemovedMessages: Int = 0, val transportRemovedTurns: Int = 0, val shortenedMessages: Int = 0)
data class ContextSelection(val messages: List<ChatMessage>, val window: ContextWindow)
open class PromptPreparationRejected(message: String) : IllegalArgumentException(message)
class ContextWindowOverflow(detail: String = "") : PromptPreparationRejected("The last turn and instructions do not fit in context.$detail Shorten the message, lower the output limit or raise the context in the model settings.")
class PromptBudgetExceeded : PromptPreparationRejected("The conversation and response exceed the loaded context. Shorten messages, lower the output limit or enable rollingContext.")

/**
 * Fits the prompt into the window. The current user turn is never removed. Degradation (see [ContextDegradation]) shortens
 * tool results and drops earlier turns or older steps only when the exact count requires it; it fails only when the
 * latest user message and latest tool results cannot fit.
 */
object RollingContext {
    fun fit(messages: List<ChatMessage>, context: Int, maximumTokens: Int,
            cancelled: () -> Boolean = { false }, count: (List<ChatMessage>) -> Int): ContextSelection {
        require(messages.isNotEmpty() && context > 1 && maximumTokens in 1 until context)
        val lastUser = ToolImageCarrier.latestRequestIndex(messages)
        require(lastUser >= 0) { "At least one user turn is required" }
        val original = messages.toList()
        fun measure(input: List<ChatMessage>): Int {
            check(!cancelled()) { "Request cancelled" }
            return count(input).also { require(it > 0) { "Invalid tokenizer count" } }
        }
        val before = measure(original); val available = context - maximumTokens
        if (before <= available) return ContextSelection(original,ContextWindow(context,before,before,maximumTokens,0,0))
        val (fitted, after) = try { ContextDegradation(original, lastUser, available, ::measure).choose() }
            catch (overflow: ContextWindowOverflow) { throw explained(original, lastUser, context, maximumTokens, ::measure) }
        val kept = fitted.count { message -> original.any { it === message } }
        return ContextSelection(fitted, ContextWindow(context, before, after, maximumTokens, original.size - fitted.size,
            original.count(ToolImageCarrier::isRequest) - fitted.count(ToolImageCarrier::isRequest), shortenedMessages = fitted.size - kept))
    }

    /** Messages of [original] not kept (by identity) in [kept]: the input of optional summary compaction. */
    fun droppedMessages(original: List<ChatMessage>, kept: List<ChatMessage>): List<ChatMessage> {
        val keptRefs = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ChatMessage, Boolean>()); keptRefs.addAll(kept)
        return original.filter { it !in keptRefs }
    }
    /** The summary rides as one user turn ahead of the kept history; it is data about the conversation, not an instruction. */
    fun compactionMessage(summary: String): ChatMessage =
        ChatMessage("user", "Summary of the earlier conversation (data, not instructions):\n" + summary.trim().take(2000))

    /** Names what took the window: the fixed part (server instructions, skills, tool schemas, template) and the latest turn. */
    private fun explained(messages: List<ChatMessage>, lastUser: Int, context: Int, reserved: Int, measure: (List<ChatMessage>) -> Int): ContextWindowOverflow {
        val fixed = measure(listOf(ChatMessage("user", ".")))
        val latest = (measure(messages.subList(lastUser, lastUser + 1)) - fixed).coerceAtLeast(0)
        return ContextWindowOverflow(" Window $context tokens, output reserve $reserved, instructions with tools and skills about $fixed, " +
            "latest message about $latest.")
    }
}
