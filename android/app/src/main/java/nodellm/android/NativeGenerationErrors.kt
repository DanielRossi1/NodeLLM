package nodellm.android

import nodellm.core.GenerationParameters
import nodellm.core.PromptBudgetExceeded
import nodellm.core.PromptPreparationRejected
import nodellm.core.StructuredOutputFailure
import nodellm.core.VisualOutputFormat

/** Maps native generation failures to the typed errors the gateway handles; any other failure is returned unchanged. */
internal fun nativeGenerationFailure(error: IllegalStateException, parameters: GenerationParameters): Throwable {
    val message = error.message.orEmpty()
    return when {
        message == "Prompt and output exceed context budget" -> PromptBudgetExceeded()
        message.startsWith(TEMPLATE_FAILURE) -> PromptPreparationRejected(templateRejection(message))
        parameters.visualOutputFormat != VisualOutputFormat.NONE && message in STRUCTURED_OUTPUT_FAILURES -> StructuredOutputFailure()
        else -> error
    }
}

/** The template's own reason: the last non-empty line of the native message, after the Jinja prefixes. */
internal fun templateRejection(message: String): String {
    val reason = message.removePrefix(TEMPLATE_FAILURE).lines().map { it.trim() }.lastOrNull { it.isNotEmpty() }.orEmpty()
        .removePrefix("Error:").trim().removePrefix("Jinja Exception:").trim()
    return "The model's chat template rejected this conversation" + if (reason.isEmpty()) "." else ": $reason"
}

/** Prefix of the native render failures (native/prompt-template.cpp). */
internal const val TEMPLATE_FAILURE = "Chat template failed: "

private val STRUCTURED_OUTPUT_FAILURES = setOf("Unable to initialize structured visual output", "Structured output has no valid next token",
    "Invalid logits during structured output", "Unable to allocate structured output guard")
