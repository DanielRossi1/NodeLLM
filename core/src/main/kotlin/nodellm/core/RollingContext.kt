package nodellm.core

/** Counts refer to the exact rendered prompt, including server instructions and tool schemas. [shortenedMessages] counts tool results cut to excerpts. */
data class ContextWindow(val contextSize: Int, val promptTokensBefore: Int, val promptTokensAfter: Int,
                         val reservedOutputTokens: Int, val removedMessages: Int, val removedTurns: Int,
                         val transportRemovedMessages: Int = 0, val transportRemovedTurns: Int = 0, val shortenedMessages: Int = 0)
data class ContextSelection(val messages: List<ChatMessage>, val window: ContextWindow)
open class PromptPreparationRejected(message: String) : IllegalArgumentException(message)
class ContextWindowOverflow : PromptPreparationRejected("The last turn and instructions do not fit in context. Shorten the message or lower the output limit.")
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
        val lastUser = messages.indexOfLast { it.role == "user" }
        require(lastUser >= 0) { "At least one user turn is required" }
        val original = messages.toList()
        fun measure(input: List<ChatMessage>): Int {
            check(!cancelled()) { "Request cancelled" }
            return count(input).also { require(it > 0) { "Invalid tokenizer count" } }
        }
        val before = measure(original); val available = context - maximumTokens
        if (before <= available) return ContextSelection(original,ContextWindow(context,before,before,maximumTokens,0,0))
        val (fitted, after) = ContextDegradation(original, lastUser, available, ::measure).choose()
        val kept = fitted.count { message -> original.any { it === message } }
        return ContextSelection(fitted, ContextWindow(context, before, after, maximumTokens, original.size - fitted.size,
            original.count { it.role == "user" } - fitted.count { it.role == "user" }, shortenedMessages = fitted.size - kept))
    }
}
