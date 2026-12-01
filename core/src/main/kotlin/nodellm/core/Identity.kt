package nodellm.core

enum class Role { MASTER, USER }
enum class Channel { NATIVE, HTTP }
enum class Decision { ALLOW, ASK, DENY }

data class Identity(
    val userId: String,
    val clientId: String,
    val role: Role,
    val scopes: Set<String>
) {
    init {
        require(userId.isNotBlank() && clientId.isNotBlank())
    }
}

object Access {
    fun mayAdminister(identity: Identity, channel: Channel): Boolean =
        identity.role == Role.MASTER && channel == Channel.NATIVE

    fun mayAccess(identity: Identity, owner: String, scope: String): Boolean =
        identity.userId == owner && scope in identity.scopes
}

object Scopes {
    /** Scopes of every issued client key and of the phone master's own chat identity. */
    val user = setOf("inference:submit", "jobs:read", "jobs:cancel")
}
