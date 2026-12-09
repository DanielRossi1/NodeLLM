package nodellm.gateway

import nodellm.core.ChatMessage
private val NON_LETTERS = Regex("[^\\p{L}]+")

/**
 * Whether the latest user turn asks to delete a file. Only then is [ProjectDeleteTool] offered, because its schema costs prompt
 * tokens on every turn; the master still approves each deletion. Italian and English words, matched as whole lowercase words.
 */
object ProjectDeleteRequest {
    private val WORDS = setOf(
        // Italian
        "elimina", "eliminare", "elimini", "eliminalo", "eliminarlo", "eliminali", "eliminami", "cancella", "cancellare", "cancelli",
        "cancellalo", "cancellarlo", "cancellali", "rimuovi", "rimuovere", "rimuovilo", "rimuoverlo",
        // English
        "delete", "deleted", "deleting", "remove", "erase", "trash",
    )

    fun asked(messages: List<ChatMessage>): Boolean {
        val latest = messages.lastOrNull { it.role == "user" }?.content ?: return false
        return latest.lowercase().split(NON_LETTERS).any { it in WORDS }
    }
}
