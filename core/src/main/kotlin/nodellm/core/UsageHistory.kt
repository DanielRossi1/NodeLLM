package nodellm.core

/** Counters of one UTC day for one key. */
data class DayUsage(val day: Long, val requests: Long = 0, val promptTokens: Long = 0, val completionTokens: Long = 0) {
    fun validate() = require(day >= 0 && requests >= 0 && promptTokens >= 0 && completionTokens >= 0)
}

/** Bounded per-day history kept inside the key record; days without activity are not stored. */
object UsageHistory {
    const val DAYS = 31

    /**
     * Adds to [day] and keeps only the [DAYS] days ending at the newest one, sorted. A lease settled after
     * midnight still counts on the day it was reserved without dropping the newer day.
     */
    fun add(history: List<DayUsage>?, day: Long, requests: Long = 0, prompt: Long = 0, completion: Long = 0): List<DayUsage> {
        val newest = maxOf(day, history?.maxOfOrNull { it.day } ?: day)
        if (day <= newest - DAYS) return history ?: emptyList()
        val current = (history ?: emptyList()).filter { it.day > newest - DAYS }
        val today = current.firstOrNull { it.day == day } ?: DayUsage(day)
        val updated = today.copy(requests = (today.requests + requests).coerceAtLeast(0), promptTokens = today.promptTokens + prompt,
            completionTokens = today.completionTokens + completion)
        return (current.filter { it.day != day } + updated).sortedBy { it.day }
    }
}
