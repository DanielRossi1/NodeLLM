package nodellm.gateway

import nodellm.core.QueueFull
import nodellm.core.UsageLimit
import nodellm.core.UsageLimitReason

/** Marker for messages deliberately written for a remote client. */
internal interface ClientSafeFailure {
    val clientMessage: String
}

internal class ConversationFailure(override val clientMessage: String) : RuntimeException(clientMessage), ClientSafeFailure

/** A tool input refused with a message written for the model (missing path, bad argument): the run keeps the text, not "Tool failed.". */
internal class ToolInputFailure(override val clientMessage: String) : RuntimeException(clientMessage), ClientSafeFailure

internal fun Throwable.clientMessageOr(fallback: String): String =
    (this as? ClientSafeFailure)?.clientMessage?.takeIf { it.isNotBlank() }
        ?: when (this::class) {
            ToolDenied::class -> "The master denied this tool."
            QueueFull::class -> "The queue is full. Try again later."
            ToolProtocolError::class -> (this as ToolProtocolError).clientMessage.takeIf { it.isNotBlank() } ?: fallback
            UsageLimit::class -> when ((this as UsageLimit).reason) {
                UsageLimitReason.PER_REQUEST -> "The per-request token limit was exceeded. Reduce max_tokens."
                UsageLimitReason.DAILY -> "The daily output-token budget is exhausted. Wait for the quota to reset."
                null -> "The token budget for this request was exceeded."
            }
            ContextBudgetExceeded::class -> "The requested output limit exceeds the loaded model's context."
            else -> fallback
        }

internal inline fun requireRun(condition: Boolean, message: () -> String) {
    if (!condition) throw ConversationFailure(message())
}

internal fun failRun(message: String): Nothing = throw ConversationFailure(message)

/** For an error nobody wrote a message for: its type (never its text, which may hold paths or prompts) is shown and logged, so the cause is findable. */
internal fun Throwable.unexpectedMessage(): String {
    val kind = javaClass.simpleName.ifBlank { "Error" }
    val frame = stackTrace.firstOrNull()?.let { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" } ?: "unknown"
    ToolCallDiagnostics.sink("Conversation failed unexpectedly: $kind at $frame")
    return "Conversation failed (internal error: $kind)."
}
