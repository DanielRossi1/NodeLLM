package nodellm.core

/**
 * Restores a stored key record at startup without stopping the node. Out-of-range legacy numbers are clamped to the
 * limits in force; a record that still fails validation (for example a damaged usage history or blank name) is kept,
 * suspended, with a reason the master can read. Nothing is dropped silently.
 */
internal object KeyRecordRepair {
    fun restore(stored: ClientSettings?): ClientSettings {
        val repaired = sanitized(stored ?: ClientSettings(createdAt = 0, maximumTokens = 2048))
        return try {
            repaired.validate(); repaired
        } catch (_: IllegalArgumentException) {
            repaired.copy(suspended = true, disabledReason = DISABLED_REASON)
        }
    }

    private fun sanitized(base: ClientSettings) = base.copy(
        createdAt = base.createdAt.coerceAtLeast(0), expiresAt = base.expiresAt.coerceAtLeast(0),
        revokedAt = base.revokedAt.coerceAtLeast(0), lastUsedAt = base.lastUsedAt.coerceAtLeast(0),
        priority = PriorityLevel.legacyClient(base.priority).weight,
        maximumTokens = base.maximumTokens.coerceIn(1, 2048), dailyTokenLimit = base.dailyTokenLimit.coerceIn(1, 100_000_000),
        maximumTokensCeiling = (base.maximumTokensCeiling ?: base.maximumTokens).coerceIn(1, 2048),
        dailyTokenCeiling = (base.dailyTokenCeiling ?: base.dailyTokenLimit).coerceIn(1, 100_000_000),
        usageDay = base.usageDay.coerceAtLeast(0), usedTokens = base.usedTokens.coerceAtLeast(0),
        promptTokens = base.promptTokens.coerceAtLeast(0), completionTokens = base.completionTokens.coerceAtLeast(0),
        requestCount = base.requestCount.coerceAtLeast(0))

    const val DISABLED_REASON = "The stored settings could not be repaired, so the key is disabled. Delete it from the archive and create it again."
}
