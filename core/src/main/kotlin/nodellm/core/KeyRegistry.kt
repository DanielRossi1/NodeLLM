package nodellm.core

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

data class IssuedKey(val id: String, val secret: String)
private data class RegisteredKey(val identity: Identity, val digest: ByteArray, val settings: ClientSettings)
data class KeyRecord(val identity: Identity, val sha256: String, val settings: ClientSettings? = null)

/** Stores digests only. Persistence and platform-protected storage are adapters. */
class KeyRegistry(records: List<KeyRecord> = emptyList(), private val persist: (List<KeyRecord>) -> Unit = {}) {
    private val keys = mutableMapOf<String, RegisteredKey>()
    private val random = SecureRandom()

    init {
        require(records.size <= 256)
        records.forEach { record ->
            val identity = record.identity
            require(identity.role == Role.USER && identity.userId.isNotBlank() && identity.scopes.isNotEmpty())
            UUID.fromString(identity.clientId)
            require(record.sha256.matches(Regex("[0-9a-f]{64}")))
            require(identity.clientId !in keys)
            keys[identity.clientId] = RegisteredKey(identity, record.sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
                KeyRecordRepair.restore(record.settings))
        }
    }

    @Synchronized
    fun status(identity: Identity): KeyStatus? = keys[identity.clientId]?.takeIf { it.identity == identity }
        ?.let { KeyStatus.of(it.identity.userId, it.settings, System.currentTimeMillis()) }
    @Synchronized fun active(identity: Identity): Boolean = status(identity) == KeyStatus.ACTIVE
    @Synchronized fun requestMaximum(identity: Identity): Int? = keys[identity.clientId]?.takeIf { it.identity == identity && active(identity) }?.settings?.maximumTokens

    @Synchronized
    fun list(actor: Identity, channel: Channel): List<Identity> {
        admin(actor, channel)
        return keys.values.map { it.identity }
    }

    @Synchronized
    fun priority(clientId: String): PriorityLevel =
        keys[clientId]?.settings?.priority?.let(PriorityLevel::of) ?: PriorityLevel.NORMAL

    private fun admin(actor: Identity, channel: Channel) = check(Access.mayAdminister(actor, channel)) { "Native master access required" }
    /** Persists first, so a failed write leaves the in-memory key unchanged. */
    private fun update(id: String, change: (ClientSettings) -> ClientSettings) {
        val key = keys[id] ?: throw IllegalArgumentException("Key not found.")
        val replacement = key.copy(settings = change(key.settings))
        save(keys + (id to replacement)); keys[id] = replacement
    }
    private fun save(candidate: Map<String, RegisteredKey>) {
        persist(candidate.values.map { KeyRecord(it.identity, it.digest.joinToString("") { byte -> "%02x".format(byte.toInt() and 255) }, it.settings) })
    }

    @Synchronized
    /** [name] is the display name; the userId is random unless [attachToUser] names the existing user of that name. */
    fun issue(actor: Identity, channel: Channel, name: String, scopes: Set<String>, settings: ClientSettings = ClientSettings(),
              attachToUser: String? = null): IssuedKey {
        admin(actor, channel)
        require(scopes.isNotEmpty())
        val userId = KeyNames.userFor(name, attachToUser, keys.values.map { it.identity.userId to (it.settings.label ?: it.identity.userId) })
        check(keys.size < 256) { "The 256-key limit was reached: delete revoked keys from the archive." }
        settings.validate()
        require(settings.expiresAt == 0L || settings.expiresAt > System.currentTimeMillis())
        val id = UUID.randomUUID().toString()
        val bytes = ByteArray(32).also { random.nextBytes(it) }
        val secret = "$id.${Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)}"
        val key = RegisteredKey(Identity(userId, id, Role.USER, scopes.toSet()), digest(secret), settings.copy(label = name.trim()))
        save(keys + (id to key))
        keys[id] = key
        return IssuedKey(id, secret)
    }

    @Synchronized
    fun authenticate(secret: String): Identity? = inspect(secret)?.takeIf { it.second == KeyStatus.ACTIVE }?.first

    /** Status of the key only when [secret] matches its digest; a wrong or unknown secret learns nothing. */
    @Synchronized
    fun inspect(secret: String): Pair<Identity, KeyStatus>? {
        if (secret.length !in 70..100) return null
        val key = keys[secret.substringBefore('.')] ?: return null
        if (!MessageDigest.isEqual(key.digest, digest(secret))) return null
        return key.identity to KeyStatus.of(key.identity.userId, key.settings, System.currentTimeMillis())
    }

    /** Stops authentication at once; the record stays in the history until [forget]. */
    @Synchronized
    fun revoke(actor: Identity, channel: Channel, id: String): Boolean {
        admin(actor, channel)
        val key = keys[id] ?: return false
        if (key.settings.revokedAt == 0L) update(id) { it.copy(revokedAt = System.currentTimeMillis()) }
        return true
    }

    @Synchronized
    fun suspend(actor: Identity, channel: Channel, id: String, suspended: Boolean) {
        admin(actor, channel)
        update(id) { check(it.revokedAt == 0L) { "A revoked key cannot be reactivated." }
            check(suspended || it.disabledReason == null) { KeyRecordRepair.DISABLED_REASON }; it.copy(suspended = suspended) }
    }

    /** Permanently deletes the record, whatever its state. */
    @Synchronized
    fun forget(actor: Identity, channel: Channel, id: String): Boolean {
        admin(actor, channel)
        if (id !in keys) return false
        save(keys - id); keys.remove(id)
        return true
    }

    @Synchronized fun details(actor: Identity, channel: Channel): List<Pair<Identity, ClientSettings>> {
        admin(actor, channel)
        return keys.values.map { it.identity to it.settings }
    }
    /** Changes only the master-editable limits; usage and lifecycle fields are kept. */
    @Synchronized fun configure(actor: Identity, channel: Channel, id: String, settings: ClientSettings) {
        admin(actor, channel); settings.validate()
        update(id) { check(it.revokedAt == 0L) { "A revoked key cannot be edited." }; it.copy(expiresAt = settings.expiresAt, priority = settings.priority,
            maximumTokens = settings.maximumTokens, dailyTokenLimit = settings.dailyTokenLimit) }
    }
    @Synchronized fun reserve(identity: Identity, tokens: Int): TokenLease {
        check(active(identity)) { "Identity expired or revoked" }
        val key = keys.getValue(identity.clientId)
        val settings = key.settings
        val day = System.currentTimeMillis() / 86_400_000
        val used = if (settings.usageDay == day) settings.usedTokens else 0
        if (tokens > settings.maximumTokens) throw UsageLimit("Per-request limit: ${settings.maximumTokens} output tokens.", UsageLimitReason.PER_REQUEST)
        if (used + tokens > settings.dailyTokenLimit) throw UsageLimit("Daily output token budget exhausted.", UsageLimitReason.DAILY)
        update(identity.clientId) { it.copy(usageDay = day, usedTokens = used + tokens, requestCount = it.requestCount + 1,
            lastUsedAt = System.currentTimeMillis(), daily = UsageHistory.add(it.daily, day, requests = 1)) }
        return TokenLease { outcome -> synchronized(this) {
            if (identity.clientId !in keys) return@synchronized
            val actual = outcome?.completionTokens?.toLong() ?: tokens.toLong()
            update(identity.clientId) { current -> current.copy(
                usedTokens = if (current.usageDay == day) (current.usedTokens - tokens + actual).coerceAtLeast(0) else current.usedTokens,
                promptTokens = current.promptTokens + (outcome?.promptTokens ?: 0),
                completionTokens = current.completionTokens + actual,
                daily = UsageHistory.add(current.daily, day, prompt = (outcome?.promptTokens ?: 0).toLong(), completion = actual)) }
        } }
    }

    private fun digest(secret: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(secret.toByteArray(Charsets.UTF_8))
}
