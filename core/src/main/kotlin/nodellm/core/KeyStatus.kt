package nodellm.core

/** Lifecycle of a client key as shown to the master. Only [ACTIVE] keys authenticate. */
enum class KeyStatus {
    ACTIVE, SUSPENDED, REVOKED, EXPIRED, RESERVED;

    companion object {
        /** Names of former master identities; such records can never authenticate. */
        val reservedNames = setOf("master", "native-master", "phone-user")

        fun of(userId: String, settings: ClientSettings, now: Long): KeyStatus = when {
            userId.lowercase() in reservedNames -> RESERVED
            settings.revokedAt > 0 -> REVOKED
            settings.expiresAt in 1..now -> EXPIRED
            settings.suspended -> SUSPENDED
            else -> ACTIVE
        }
    }
}
