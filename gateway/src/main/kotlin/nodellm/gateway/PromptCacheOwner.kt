package nodellm.gateway

import nodellm.core.Identity

/** Opaque owner of a runtime KV prefix: derived only from the authenticated identity, one value per user. */
object PromptCacheOwner {
    fun of(identity: Identity): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest("nodellm-prompt-cache:${identity.userId}".toByteArray()).joinToString("") { "%02x".format(it) }
}
