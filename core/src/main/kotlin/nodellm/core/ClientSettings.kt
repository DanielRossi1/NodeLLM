package nodellm.core

import java.util.concurrent.atomic.AtomicBoolean

data class ClientSettings(
    val createdAt: Long = System.currentTimeMillis(), val expiresAt: Long = 0,
    val priority: Int = PriorityLevel.NORMAL.weight, val maximumTokens: Int = 512, val dailyTokenLimit: Long = 100_000,
    val usageDay: Long = 0, val usedTokens: Long = 0, val promptTokens: Long = 0,
    val completionTokens: Long = 0, val requestCount: Long = 0,
    val suspended: Boolean = false, val revokedAt: Long = 0, val lastUsedAt: Long = 0,
    /** Last [UsageHistory.DAYS] active UTC days; null in records written before this field existed. */
    val daily: List<DayUsage>? = null,
    /** Master-chosen display name. Null in records written before names were separate from the userId. */
    val label: String? = null,
    /** Set when a stored record could not be repaired at startup: the key stays suspended and cannot be reactivated. */
    val disabledReason: String? = null,
    /** Set before a user's data is erased and cleared only when the key is forgotten: a crash between the two is completed later. */
    val purgePending: Boolean = false,
    /** Master-set ceilings for the limits a client may choose for itself; null only in old records, restored to the current limits. */
    val maximumTokensCeiling: Int? = null, val dailyTokenCeiling: Long? = null
) {
    fun validate() {
        require(createdAt >= 0 && expiresAt >= 0 && revokedAt >= 0 && lastUsedAt >= 0); PriorityLevel.of(priority)
        label?.let { require(it.isNotBlank() && it.length <= KeyNames.MAX_LENGTH) }
        require(maximumTokens in 1..2048 && dailyTokenLimit in 1..100_000_000)
        maximumTokensCeiling?.let { require(it in 1..2048) }; dailyTokenCeiling?.let { require(it in 1..100_000_000) }
        require(usageDay >= 0 && usedTokens >= 0 && promptTokens >= 0 && completionTokens >= 0 && requestCount >= 0)
        daily?.let { days -> require(days.size <= UsageHistory.DAYS && days.map { it.day }.distinct().size == days.size); days.forEach(DayUsage::validate) }
    }
}
enum class UsageLimitReason { PER_REQUEST, DAILY }
class UsageLimit(message: String, val reason: UsageLimitReason? = null) : IllegalArgumentException(message)
class TokenLease(private val settle: (GenerationOutcome?) -> Unit) {
    private val finished = AtomicBoolean()
    fun finish(outcome: GenerationOutcome?) { if (finished.compareAndSet(false, true)) settle(outcome) }
    /** The request was never admitted (full queue): the reservation is returned and the request is not counted. */
    fun refuse() = finish(REFUSED)
    companion object { val REFUSED = GenerationOutcome(FinishReason.CANCELLED, 0, 0) }
}
