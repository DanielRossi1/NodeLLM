package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.KeyRegistry

/** A client key sets its own token limits (the master sets the initial values at creation). */
internal fun meLimits(keys: KeyRegistry, identity: Identity, body: ByteArray): Reply {
    val fields = try { JsonFields(body, setOf("maximumTokens", "dailyTokenLimit")) }
        catch (error: IllegalArgumentException) { return Reply.error(400, "INVALID_LIMITS", error.message ?: "Invalid token limits.") }
    val maximum = try { fields.int("maximumTokens") } catch (error: IllegalArgumentException) { return Reply.error(400, "INVALID_LIMITS", error.message ?: "Invalid maximumTokens.") }
    val daily = try { fields.long("dailyTokenLimit") } catch (error: IllegalArgumentException) { return Reply.error(400, "INVALID_LIMITS", error.message ?: "Invalid dailyTokenLimit.") }
    return try {
        keys.updateOwnLimits(identity, maximum, daily)
        val own = keys.ownLimits(identity)
        Reply.json(200, mapOf("maximumTokens" to own?.first, "dailyTokenLimit" to own?.second, "dailyUsedTokens" to own?.third))
    } catch (error: IllegalStateException) { Reply.error(400, "INVALID_LIMITS", error.message ?: "Token limits cannot be changed.") }
      catch (error: IllegalArgumentException) { Reply.error(400, "INVALID_LIMITS", error.message ?: "Invalid token limits.") }
}
