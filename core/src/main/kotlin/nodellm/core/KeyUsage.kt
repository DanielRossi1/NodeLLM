package nodellm.core

/**
 * Daily budget rules. A lease reserves output tokens on the UTC day [day] of its reservation.
 * Settled on the same day: the reservation is replaced by the actual tokens. Settled after midnight: the reservation
 * belonged to a bucket that no longer counts, so the actual tokens are charged to the day of settlement and
 * [ClientSettings.usedTokens] stays correct for today. The per-day history keeps crediting the reservation day.
 */
internal object KeyUsage {
    const val DAY_MILLIS = 86_400_000L

    fun reserved(current: ClientSettings, day: Long, tokens: Int, now: Long): ClientSettings {
        val used = if (current.usageDay == day) current.usedTokens else 0
        return current.copy(usageDay = day, usedTokens = used + tokens, requestCount = current.requestCount + 1,
            lastUsedAt = now, daily = UsageHistory.add(current.daily, day, requests = 1))
    }

    /** The request never entered the queue: it is not counted and its reservation is returned. */
    fun refused(current: ClientSettings, day: Long, tokens: Int) = current.copy(
        requestCount = (current.requestCount - 1).coerceAtLeast(0),
        usedTokens = if (current.usageDay == day) (current.usedTokens - tokens).coerceAtLeast(0) else current.usedTokens,
        daily = UsageHistory.add(current.daily, day, requests = -1))

    fun settled(current: ClientSettings, day: Long, tokens: Int, today: Long, outcome: GenerationOutcome?): ClientSettings {
        val actual = outcome?.completionTokens?.toLong() ?: tokens.toLong()
        val prompt = (outcome?.promptTokens ?: 0).toLong()
        val used = when {
            current.usageDay == day && day == today -> (current.usedTokens - tokens + actual).coerceAtLeast(0)
            current.usageDay == today -> current.usedTokens + actual
            else -> actual
        }
        return current.copy(usageDay = today, usedTokens = used, promptTokens = current.promptTokens + prompt,
            completionTokens = current.completionTokens + actual, daily = UsageHistory.add(current.daily, day, prompt = prompt, completion = actual))
    }
}
