package nodellm.gateway

import nodellm.core.*

/**
 * The single server decision of whether the model's template opens a reasoning block for a turn. It reuses the switch
 * NativePrompt renders ([TurnComplexity.thinkingFor]) and the model that serves the request, so clients never guess
 * from capabilities: a SHORT greeting or effort low answers without a reasoning block.
 */
object ReasoningStart {
    /** The model is selected as JobEngine selects it; no matching model means no template prefix. */
    fun prefilled(models: List<ModelCapabilities>, request: GenerationRequest): Boolean {
        val model = models.firstOrNull { it.id == request.model || request.model == null } ?: return false
        val prefilled = if (request.parameters.thinkingEffort == "low") model.prefilledReasoningLow else model.prefilledReasoning
        return prefilled && TurnComplexity.thinkingFor(request.messages, request.parameters)
    }
}
