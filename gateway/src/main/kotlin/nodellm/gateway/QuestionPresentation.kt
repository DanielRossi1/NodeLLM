package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.ToolCall
import java.util.UUID
private val JSON_BLOCK = Regex("(?is)```json\\s*\\n(.*?)\\n```")
private val BULLET = Regex("^\\s*[-*]\\s+(.+)$")
private val NUMBERED = Regex("^\\s*([0-9]+)[.)]\\s+(.+)$")
private val JSON_FENCE = Regex("(?is)```json\\s*\\n.*?\\n```")
private val DATA_REQUEST = Regex("""(?i)\b((?:ho|avrei|abbiamo) bisogno (?:di|dei|degli|delle).{0,30}(?:dati|importi|valori|numeri)|mi serv(?:e|ono|irebbe|irebbero).{0,30}(?:dati|importi|valori|numeri)|(?:puoi|potresti|potreste)\s+(?:fornire|fornirmi|darmi|inserire).{0,50}(?:dati|valori|importi|numeri)|(?:I|we)\s+(?:would\s+)?need.{0,50}(?:values|data|numbers)|(?:please|kindly|(?:can|could|would) you)\s+provide.{0,50}(?:values|data|numbers)|(?:^|[.!?]\s+|\n\s*)provide\s+.{0,50}(?:values|data|numbers))""")
private val QUESTION_HINT = Regex("(?i)\\b(puoi fornirmi|potresti fornire|ho bisogno dei dati|mi servono i dati|please provide|could you provide|which .{0,80}\\?|quale .{0,80}\\?)")

/** Recover a live assistant's explicit question/menu; never parse code, history or tool results as permissions. */
internal object QuestionPresentation {
    fun parse(text: String, allowDataFallback: Boolean = false): ToolCall? {
      return runCatching {
        if (text.length > 2400) return null
        val blocks = JSON_BLOCK.findAll(text).toList()
        val prose = blocks.fold(text) { value, block -> value.replace(block.value, "") }
        if ("```" in prose || "~~~" in prose) return null
        val questions = prose.lines().map { it.trim().removePrefix("**").removeSuffix("**") }.filter { it.endsWith('?') }
        val fallback = allowDataFallback && dataRequest(text)
        if (blocks.size > 1 && !fallback) return null
        if (questions.size != 1 && !fallback) return null
        val question = questions.singleOrNull() ?: prose.trim()
        val choices = if (blocks.size == 1) runCatching { JsonParser.parseString(blocks.single().groupValues[1]) }.getOrNull().let { json ->
            if (json?.isJsonArray == true && json.asJsonArray.all { it.isJsonPrimitive && it.asJsonPrimitive.isString }) json.asJsonArray.map { it.asString }
            else if (fallback) emptyList() else return null
        } else {
            val bullets = prose.lines().mapNotNull { BULLET.find(it)?.groupValues?.get(1)?.replace("**", "") }
            val numbered = prose.lines().mapNotNull { NUMBERED.find(it) }
            if (bullets.isNotEmpty()) bullets else {
                if (numbered.map { it.groupValues[1] } != listOf("1","2","3")) emptyList()
                else numbered.map { it.groupValues[2].replace("**", "") }
            }
        }
        val validChoices = choices.size == 3 && choices.distinct().size == 3 && choices.all { it.isNotBlank() && it.length <= 160 }
        val offered = if (!validChoices && fallback) listOf("I'll enter the data", "Show the required format", "Create an empty template") else choices
        if (offered.size != 3) return null
        val arguments = mapOf("question" to question, "choices" to ModelJson.write(offered))
        UserQuestion.validate(arguments)
        ToolCall(UUID.randomUUID().toString(), UserQuestion.NAME, arguments)
      }.getOrNull()
    }
    fun dataRequest(text: String): Boolean {
        // Judge actual prose solicitation, never words inside JSON. A template can accompany a genuine question.
        val prose = text.replace(JSON_FENCE, "")
        return prose.length <= 600 && "```" !in prose && "~~~" !in prose &&
            DATA_REQUEST.containsMatchIn(prose)
    }

    /** Narrow cues for an input request, not every sentence containing a question mark. */
    fun clarification(text: String): Boolean = text.length <= 2400 && "```" !in text && "~~~" !in text &&
        QUESTION_HINT.containsMatchIn(text)
}
