package nodellm.core

import java.util.UUID

/** BUG-G2 startup: a legacy record with out-of-range values is repaired (clamped), and one that cannot be repaired is loaded
 *  disabled with a reason, instead of stopping the node. A disabled key cannot be reactivated. */
fun main() {
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    fun record(name: String, settings: ClientSettings?) =
        KeyRecord(Identity(name, UUID.randomUUID().toString(), Role.USER, Scopes.user), "a".repeat(64), settings)
    val clamped = record("legacy-clamped", ClientSettings(createdAt = 1, maximumTokens = 5000, dailyTokenLimit = 0, priority = 7))
    val broken = record("legacy-broken", ClientSettings(createdAt = 1, maximumTokens = 512, dailyTokenLimit = 100, priority = 50, usedTokens = -4))
    val dayLimitBroken = record("legacy-days", ClientSettings(createdAt = 1, daily = listOf(DayUsage(day = -1))))
    val blankName = record("legacy-blank", ClientSettings(createdAt = 1, label = "  "))
    val keys = KeyRegistry(listOf(clamped, broken, dayLimitBroken, blankName))   // Must not throw at startup.

    val repaired = keys.details(master, Channel.NATIVE).single { it.first.userId == "legacy-clamped" }.second
    check(repaired.maximumTokens == 2048 && repaired.dailyTokenLimit == 1L && repaired.priority == PriorityLevel.LOW.weight) {
        "out-of-range values are clamped to the limits in force: $repaired" }
    check(keys.status(clamped.identity) == KeyStatus.ACTIVE) { "a clamped record keeps working" }

    val disabled = keys.details(master, Channel.NATIVE).single { it.first.userId == "legacy-days" }.second
    check(disabled.suspended && disabled.disabledReason != null && disabled.daily != null) { "an unrepairable record is disabled with a reason" }
    check(keys.status(dayLimitBroken.identity) == KeyStatus.SUSPENDED && keys.authenticate("x".repeat(80)) == null)
    check(runCatching { keys.suspend(master, Channel.NATIVE, dayLimitBroken.identity.clientId, false) }.isFailure) {
        "a disabled key cannot be reactivated" }
    check(keys.status(broken.identity) == KeyStatus.ACTIVE) { "a usage counter below zero is repaired, not disabled" }
    check(keys.details(master, Channel.NATIVE).single { it.first.userId == "legacy-blank" }.second.disabledReason != null) { "a blank name is disabled, not dropped" }

    println("Key record repair checks passed: out-of-range legacy values clamp, unrepairable records load disabled with a reason, no startup failure")
}
