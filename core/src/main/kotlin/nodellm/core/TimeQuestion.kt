package nodellm.core

/**
 * Detects a question about the current time or date by its words, in Italian and English. A SHORT turn carries no
 * per-turn tail, so this is the one case where a short message still needs the node clock.
 */
object TimeQuestion {
    private val WORDS = setOf("ore", "ora", "orario", "oggi", "data", "domani", "ieri", "time", "date", "today", "tomorrow", "yesterday", "hour", "clock")

    fun asks(text: String): Boolean = text.lowercase().split(Regex("[^\\p{L}]+")).any { it in WORDS }
}
