package nodellm.android

import nodellm.core.ChatMessage
import nodellm.core.Endpoints
import nodellm.core.FixedPrompt
import nodellm.core.GenerationParameters
import nodellm.core.ModelPreset
import nodellm.core.NodeInstructions
import nodellm.core.ModelTool
import nodellm.gateway.BuiltinSkills
import nodellm.gateway.ModelToolCatalog
import nodellm.gateway.ToolCallInstructions
import nodellm.gateway.UserQuestion
import nodellm.gateway.control

private const val COUNT_TIMEOUT_MILLIS = 8_000L

/**
 * What the default master chat repeats on every turn. For the loaded model the real prompt (template, skills, tool schemas) is
 * tokenized once through the existing prompt-token path and cached; any other model gets the text-based estimate.
 */
internal fun NodeRuntime.fixedPrompt(preset: ModelPreset, modelId: String, count: Boolean = true): FixedPromptCount {
    val tools: List<ModelTool> = runCatching { ModelToolCatalog.select(toolBroker, master, listOf(BuiltinSkills.NAME, UserQuestion.NAME)) }.getOrDefault(emptyList())
    val skills = skillText(master, null); val instructions = NodeInstructions.effective(preset.systemPrompt)
    val estimate = FixedPrompt.estimate(listOf(backend.harnessPrompt, instructions, skills, ToolCallInstructions.CONTEXT) + tools.map(FixedPrompt::text), tools.size)
    val loaded = modelStorage.activeRecord()?.id == modelId && backend.models.isNotEmpty()
    if (!loaded) return FixedPromptCount(estimate, false)
    val key = listOf(modelId, backend.harnessPrompt, instructions, skills, tools.joinToString(",") { it.name }).joinToString("\u0000").hashCode().toString()
    FixedPromptCache.get(key)?.let { return FixedPromptCount(it, true) }
    // Inside a load, or while a request runs, the worker is busy: only a count already cached is usable, so the page never waits for a generation.
    if (!count || !engine.idle() || !FixedPromptCache.mayCount(key)) return FixedPromptCount(estimate, false)
    // One short user turn, so the count is the fixed part plus a few tokens; the slider adds a message allowance separately.
    val counted = runCatching {
        engine.control(master, Endpoints.TOKENS, COUNT_TIMEOUT_MILLIS) { it.promptTokens(backend.models.first().id, listOf(ChatMessage("user", ".")),
            GenerationParameters(tools = tools, skillContext = skills)).size }
    }.getOrNull() ?: return FixedPromptCount(estimate, false).also { FixedPromptCache.failed(key) }
    FixedPromptCache.put(key, counted)
    return FixedPromptCount(counted, true)
}
