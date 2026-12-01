package nodellm.core

import com.google.gson.Gson

private fun fails(block: () -> Unit) = check(runCatching(block).isFailure)

/** Suspension, revocation history and permanent deletion of client keys. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, emptySet())
    var saved = emptyList<KeyRecord>()
    var broken = false
    val keys = KeyRegistry(persist = { if (broken) error("Storage failed"); saved = it })
    val issued = keys.issue(master, Channel.NATIVE, "anna", Scopes.user, ClientSettings(maximumTokens = 16, dailyTokenLimit = 100))
    val anna = keys.authenticate(issued.secret)!!
    check(keys.status(anna) == KeyStatus.ACTIVE && keys.details(master, Channel.NATIVE).single().second.lastUsedAt == 0L)
    keys.reserve(anna, 10).finish(GenerationOutcome(FinishReason.STOP, 3, 6))
    val used = keys.details(master, Channel.NATIVE).single().second
    check(used.lastUsedAt > 0 && used.usedTokens == 6L)

    // Only the native master changes the lifecycle.
    fails { keys.suspend(anna, Channel.NATIVE, issued.id, true) }
    fails { keys.suspend(master, Channel.HTTP, issued.id, true) }
    fails { keys.forget(anna, Channel.HTTP, issued.id) }
    fails { keys.suspend(master, Channel.NATIVE, "missing", true) }

    // Suspension blocks authentication and reservations; usage and limits survive resume.
    keys.suspend(master, Channel.NATIVE, issued.id, true)
    check(keys.authenticate(issued.secret) == null && !keys.active(anna) && keys.status(anna) == KeyStatus.SUSPENDED)
    fails { keys.reserve(anna, 1) }
    check(KeyRegistry(saved).status(anna) == KeyStatus.SUSPENDED)
    keys.configure(master, Channel.NATIVE, issued.id, ClientSettings(maximumTokens = 8, dailyTokenLimit = 50))
    check(keys.status(anna) == KeyStatus.SUSPENDED) { "Editing limits must not lift a suspension" }
    keys.suspend(master, Channel.NATIVE, issued.id, false)
    check(keys.authenticate(issued.secret) == anna)
    val resumed = keys.details(master, Channel.NATIVE).single().second
    check(resumed.usedTokens == 6L && resumed.maximumTokens == 8 && resumed.lastUsedAt == used.lastUsedAt && resumed.createdAt == used.createdAt)

    // A failed write leaves the key as it was.
    broken = true
    fails { keys.suspend(master, Channel.NATIVE, issued.id, true) }
    fails { keys.revoke(master, Channel.NATIVE, issued.id) }
    check(keys.active(anna)); broken = false

    // Revocation is immediate, persistent, final and kept in the history.
    check(keys.revoke(master, Channel.NATIVE, issued.id))
    val revokedAt = keys.details(master, Channel.NATIVE).single().second.revokedAt
    check(revokedAt > 0 && keys.authenticate(issued.secret) == null && keys.status(anna) == KeyStatus.REVOKED)
    check(keys.revoke(master, Channel.NATIVE, issued.id) && keys.details(master, Channel.NATIVE).single().second.revokedAt == revokedAt)
    fails { keys.suspend(master, Channel.NATIVE, issued.id, false) }
    fails { keys.configure(master, Channel.NATIVE, issued.id, ClientSettings()) }
    val reloaded = KeyRegistry(saved)
    check(reloaded.status(anna) == KeyStatus.REVOKED && reloaded.authenticate(issued.secret) == null)
    check(!keys.revoke(master, Channel.NATIVE, "missing"))

    // Expiry is a state of its own and can be extended by the master.
    val late = keys.issue(master, Channel.NATIVE, "bruno", Scopes.user)
    val bruno = keys.authenticate(late.secret)!!
    keys.configure(master, Channel.NATIVE, late.id, ClientSettings(expiresAt = System.currentTimeMillis() - 1))
    check(keys.status(bruno) == KeyStatus.EXPIRED && keys.authenticate(late.secret) == null)
    check(keys.inspect(late.secret)?.second == KeyStatus.EXPIRED && keys.inspect(late.secret.dropLast(1) + "_") == null)
    keys.configure(master, Channel.NATIVE, late.id, ClientSettings(expiresAt = 0))
    check(keys.status(bruno) == KeyStatus.ACTIVE)

    // Permanent deletion removes the record; a lease settling afterwards is ignored.
    val lease = keys.reserve(bruno, 4)
    check(keys.forget(master, Channel.NATIVE, late.id) && !keys.forget(master, Channel.NATIVE, late.id))
    lease.finish(GenerationOutcome(FinishReason.STOP, 1, 2))
    check(keys.status(bruno) == null && keys.details(master, Channel.NATIVE).size == 1 && KeyRegistry(saved).details(master, Channel.NATIVE).size == 1)

    // Records written before this change load as active; old master keys are shown as reserved.
    val legacy = Gson().fromJson("""[{"identity":{"userId":"phone-user","clientId":"2b61b029-d367-48a3-b471-72702bd0e823","role":"USER",
        "scopes":["jobs:read"]},"sha256":"${"a".repeat(64)}","settings":{"createdAt":0,"expiresAt":0,"priority":50,"maximumTokens":2048,
        "dailyTokenLimit":100000}}]""", Array<KeyRecord>::class.java).toList()
    val old = KeyRegistry(legacy)
    val phone = old.list(master, Channel.NATIVE).single()
    check(old.status(phone) == KeyStatus.RESERVED && !old.details(master, Channel.NATIVE).single().second.suspended)
    check(old.forget(master, Channel.NATIVE, phone.clientId) && old.list(master, Channel.NATIVE).isEmpty())
    println("Key lifecycle checks passed: suspend/resume, persistent revocation history, expiry, forget, failed writes, legacy records")
}
