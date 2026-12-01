package nodellm.core

import com.google.gson.Gson

private fun rejects(block: () -> Unit) = check(runCatching(block).isFailure)

/** F1: new keys get random userIds; a shared name is refused unless the master attaches explicitly. */
fun main() {
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    var saved = emptyList<KeyRecord>()
    val keys = KeyRegistry(persist = { saved = it })

    val first = keys.issue(master, Channel.NATIVE, "laptop", Scopes.user)
    val firstUser = keys.authenticate(first.secret)!!.userId
    check(firstUser != "laptop" && UUID_PATTERN.matches(firstUser)) { "New key must not reuse its display name as userId: $firstUser" }
    check(keys.details(master, Channel.NATIVE).single().second.label == "laptop")

    // A second key with the same name is refused, and nothing is written.
    val before = saved.size
    val clash = runCatching { keys.issue(master, Channel.NATIVE, "laptop", Scopes.user) }.exceptionOrNull()
    check(clash is ClientNameTaken) { "Duplicate name must be a ClientNameTaken, got $clash" }
    check(keys.details(master, Channel.NATIVE).size == 1 && saved.size == before)
    // Names compare ignoring case and surrounding spaces.
    check(runCatching { keys.issue(master, Channel.NATIVE, "  LAPTOP ", Scopes.user) }.exceptionOrNull() is ClientNameTaken)

    // Attaching to the existing user is the explicit second-device case; the userId is shared on purpose.
    val second = keys.issue(master, Channel.NATIVE, "laptop", Scopes.user, attachToUser = firstUser)
    check(keys.authenticate(second.secret)?.userId == firstUser) { "Attached key must share the user" }
    rejects { keys.issue(master, Channel.NATIVE, "laptop", Scopes.user, attachToUser = "not-a-user") }
    check(runCatching { keys.issue(master, Channel.NATIVE, "tablet", Scopes.user, attachToUser = firstUser) }.exceptionOrNull() is ClientAttachRefused) {
        "Attach to a user with a different name must be refused"
    }

    // A revoked key still owns its data, so its name stays taken until it is forgotten.
    keys.revoke(master, Channel.NATIVE, first.id)
    check(runCatching { keys.issue(master, Channel.NATIVE, "laptop", Scopes.user) }.exceptionOrNull() is ClientNameTaken)
    check(keys.forget(master, Channel.NATIVE, first.id) && keys.forget(master, Channel.NATIVE, second.id))
    val reborn = keys.issue(master, Channel.NATIVE, "laptop", Scopes.user)
    val rebornUser = keys.authenticate(reborn.secret)!!.userId
    check(rebornUser != firstUser) { "A key created after forgetting must not inherit the old user" }

    // Labels and userIds survive a restart; invalid labels are refused.
    val reloaded = KeyRegistry(saved)
    check(reloaded.details(master, Channel.NATIVE).single().let { it.first.userId == rebornUser && it.second.label == "laptop" })
    rejects { keys.issue(master, Channel.NATIVE, "   ", Scopes.user) }
    rejects { keys.issue(master, Channel.NATIVE, "x".repeat(KeyNames.MAX_LENGTH + 1), Scopes.user) }
    rejects { keys.issue(master, Channel.NATIVE, "master", Scopes.user) }
    rejects { ClientSettings(label = " ").validate() }

    // Legacy records: the userId was the name, and there is no stored label. They keep their userId and keep the name.
    val legacy = Gson().fromJson("""[{"identity":{"userId":"anna","clientId":"2b61b029-d367-48a3-b471-72702bd0e823","role":"USER",
        "scopes":["jobs:read"]},"sha256":"${"a".repeat(64)}","settings":{"createdAt":0,"expiresAt":0,"priority":50,"maximumTokens":2048,
        "dailyTokenLimit":100000}}]""", Array<KeyRecord>::class.java).toList()
    val old = KeyRegistry(legacy)
    check(old.details(master, Channel.NATIVE).single().first.userId == "anna")
    check(runCatching { old.issue(master, Channel.NATIVE, "Anna", Scopes.user) }.exceptionOrNull() is ClientNameTaken) {
        "A legacy userId still counts as the existing user's name"
    }
    val attached = old.issue(master, Channel.NATIVE, "anna", Scopes.user, attachToUser = "anna")
    check(old.authenticate(attached.secret)?.userId == "anna")
    println("Key identity checks passed: random userIds, name conflicts (409 path), explicit attach, revoked names held, legacy userIds kept")
}

private val UUID_PATTERN = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
