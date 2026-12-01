package nodellm.gateway

import nodellm.core.ChatMessage
import nodellm.core.GenerationParameters

/**
 * Whether the latest user turn asks to save a skill or guide. This is the per-turn reason to offer [ModelSkills.CREATE]
 * besides the master's ALLOW policy. A save verb and a subject word, at most three words apart, in Italian or English:
 * "crea una skill", "ricorda questa procedura", "save this as a guide". Matching is on whole lowercase words.
 */
object SkillSaveRequest {
    private const val VERBS = "crea|creare|crei|creami|salva|salvare|salvami|ricorda|ricordati|memorizza|memorizzare|aggiungi|aggiungere|" +
        "create|make|save|remember|store|add"
    private const val SUBJECTS = "skill|skills|guida|guide|procedura|procedure"
    private const val SEPARATOR = "[^\\p{L}\\p{N}]+"
    private val PATTERN = Regex("\\b(?:$VERBS)\\b(?:$SEPARATOR\\p{L}+){0,3}?$SEPARATOR(?:$SUBJECTS)\\b")

    /** The latest turn is the client's reply when one is supplied, otherwise the last user message of the history. */
    fun asked(messages: List<ChatMessage>, parameters: GenerationParameters): Boolean {
        val latest = parameters.latestUserReply.ifBlank { messages.lastOrNull { it.role == "user" }?.content } ?: return false
        return PATTERN.containsMatchIn(latest.lowercase())
    }
}
