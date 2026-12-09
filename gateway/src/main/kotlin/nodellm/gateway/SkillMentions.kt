package nodellm.gateway

import nodellm.core.Identity

/**
 * `@name` in the latest user message preloads that guide's text before the first generation. Only guides the turn may use:
 * a deselected or invisible name is ignored, exactly as skills.read would refuse it. The text joins the turn notes.
 */
internal object SkillMentions {
    private val MENTION = Regex("(?<![\\p{L}\\p{N}_@])@([a-z][a-z0-9-]{0,47})(?![\\p{L}\\p{N}_-])")
    private const val MAXIMUM_NAMES = 4
    private const val PER_SKILL = 8_000
    private const val TOTAL = 8_000

    fun names(text: String): List<String> = MENTION.findAll(text).map { it.groupValues[1] }.distinct().take(MAXIMUM_NAMES).toList()

    fun apply(builtin: BuiltinSkills, identity: Identity, request: GenerationRequest, selected: Set<String>?): GenerationRequest {
        val latest = request.messages.lastOrNull { it.role == "user" }?.content ?: return request
        val preloaded = names(latest).mapNotNull { name ->
            if (selected != null && name !in selected) null
            else runCatching { builtin.body(identity, name, selected) }.getOrNull()?.let { "Skill $name (preloaded from @$name):\n${it.take(PER_SKILL)}" }
        }.joinToString("\n\n").take(TOTAL)
        if (preloaded.isEmpty()) return request
        return request.copy(parameters = request.parameters.copy(turnNotes = listOf(request.parameters.turnNotes, preloaded)
            .filter { it.isNotBlank() }.joinToString("\n\n")))
    }
}
