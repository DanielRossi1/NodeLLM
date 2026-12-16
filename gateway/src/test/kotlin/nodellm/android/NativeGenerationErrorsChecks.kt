package nodellm.android

import nodellm.core.GenerationParameters
import nodellm.core.PromptBudgetExceeded
import nodellm.core.PromptPreparationRejected
import nodellm.core.nativeGenerationFailure

/**
 * Regression: a chat-template render failure (Qwen3.5 rejects a lone system message) reached the user as "Inference
 * interrupted or failed". It is now a prompt rejection that names the template's own reason.
 */
fun main() {
    val text = GenerationParameters()
    val templateText = "Chat template failed: \n------------\nWhile executing CallExpression at line 79, column 24 in source:\n" +
        "...lti_step_tool %}\n    {{- raise_exception('No user query found in messages.') }}\n" +
        "Error: Jinja Exception: No user query found in messages."
    val rejected = nativeGenerationFailure(IllegalStateException(templateText), text)
    check(rejected is PromptPreparationRejected) { "a template failure is a prompt rejection, not a generic failure" }
    check(rejected.message == "The model's chat template rejected this conversation: No user query found in messages.") {
        "the message names the template reason: ${rejected.message}"
    }
    check(nativeGenerationFailure(IllegalStateException("Chat template failed: "), text).message ==
        "The model's chat template rejected this conversation.") { "an empty reason is still a precise message" }
    check(nativeGenerationFailure(IllegalStateException("Prompt and output exceed context budget"), text) is PromptBudgetExceeded) {
        "the context budget mapping is unchanged"
    }
    val other = IllegalStateException("Prompt decode failed")
    check(nativeGenerationFailure(other, text) === other) { "other native failures are returned unchanged" }
    println("Native generation error checks passed: template rejection, budget mapping and unchanged failures")
}
