package nodellm.host

import nodellm.core.ChatMessage
import nodellm.core.GenerationOutcome
import nodellm.core.GenerationParameters
import nodellm.core.InferenceBackend
import nodellm.core.ModelCapabilities
import nodellm.core.ToolProtocols

/**
 * Test-only backend of the host development server (`--fixture-model tools`): it advertises one tool-capable model so the
 * composer's tool menu can be exercised in a browser. It never infers; any generation is refused. Not part of the Android build.
 */
object FixtureModel : InferenceBackend {
    override val models = listOf(ModelCapabilities("fixture-tools", true, tools = true, toolProtocol = ToolProtocols.MINICPM_XML))

    override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                          cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome =
        throw IllegalStateException("The development fixture model does not infer.")

    override fun close() = Unit
}
