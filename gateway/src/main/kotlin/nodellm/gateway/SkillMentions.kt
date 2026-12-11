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
    /** Space kept for the English markers, so text plus markers stays within [TOTAL] plus one short line per omitted skill. */
    private const val MARKER_ROOM = 160
    /** A guide longer than [PER_SKILL] is cut only when at least this much of it fits; otherwise it is left out whole. */
    private const val MIN_CUT = 1_000

    fun names(text: String): List<String> = MENTION.findAll(text).map { it.groupValues[1] }.distinct().take(MAXIMUM_NAMES).toList()

    fun apply(builtin: BuiltinSkills, identity: Identity, request: GenerationRequest, selected: Set<String>?): GenerationRequest {
        val latest = request.messages.lastOrNull { it.role == "user" }?.content ?: return request
        val preloaded = fit(names(latest).mapNotNull { name ->
            if (selected != null && name !in selected) null
            else runCatching { builtin.body(identity, name, selected) }.getOrNull()?.let { name to it }
        })
        if (preloaded.isEmpty()) return request
        return request.copy(parameters = request.parameters.copy(turnNotes = listOf(request.parameters.turnNotes, preloaded)
            .filter { it.isNotBlank() }.joinToString("\n\n")))
    }

    /**
     * Whole skills in order within [TOTAL]. A skill that does not fit the remaining budget is left out whole and named in an
     * "Omitted" line; one longer than [PER_SKILL] is cut at a line boundary and says so. The model is never handed half a guide unmarked.
     */
    internal fun fit(skills: List<Pair<String, String>>): String {
        val parts = ArrayList<String>(); var used = 0
        for ((name, body) in skills) {
            val head = "Skill $name (preloaded from @$name):\n"
            val room = minOf(PER_SKILL, TOTAL - MARKER_ROOM - used - head.length - 2)
            val text = when {
                body.length <= room -> head + body
                body.length > PER_SKILL && room >= MIN_CUT -> head + body.take(room).substringBeforeLast('\n') +
                    "\n[Truncated: the rest of skill $name was not preloaded; read it with ${BuiltinSkills.NAME}]"
                else -> null
            }
            if (text == null) parts.add("[Omitted: skill $name was not preloaded because of the size limit; read it with ${BuiltinSkills.NAME}]")
            else { parts.add(text); used += head.length + minOf(body.length, room) + 2 }
        }
        return parts.joinToString("\n\n")
    }
}
