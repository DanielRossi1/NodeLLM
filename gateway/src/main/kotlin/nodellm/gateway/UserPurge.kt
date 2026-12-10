package nodellm.gateway

import nodellm.core.*

/** A purge refused with a stable code. Refusals are thrown before anything is erased, so the key and its data stay. */
class PurgeRefused(val status: Int, val code: String, message: String) : IllegalStateException(message)

/**
 * Deletes a revoked or expired key's user data and then forgets the key; the key is marked first
 * ([ClientSettings.purgePending]), so a crash between the two steps is completed by [resume] (the next purge
 * and the next client listing) instead of leaving a key whose data is half deleted. While a purge runs the userId is locked:
 * no key can attach to it. The user's queued and running jobs and conversation runs are cancelled and must stop
 * (bounded wait) before the erase, so no in-flight work writes data after it.
 */
internal class UserPurge(private val keys: KeyRegistry, private val jobs: JobEngine, private val conversations: ConversationEngine?,
                         private val eraser: UserDataEraser, private val waitMillis: Long = 10_000, private val pollMillis: Long = 50) {
    private val gate = Object()
    private val purging = mutableSetOf<String>()

    /** Creates a key; attaching to a user whose data is being purged is refused for as long as the purge runs. */
    fun <T> issue(attachToUser: String?, create: () -> T): T = synchronized(gate) {
        if (attachToUser != null && attachToUser in purging) throw busy()
        create()
    }

    /** Finishes purges interrupted after the mark: erases the user's data and forgets the key. Returns how many were completed. */
    fun resume(master: Identity, channel: Channel): Int = synchronized(gate) {
        val all = keys.details(master, channel)
        all.filter { (key, settings) -> settings.purgePending && key.userId !in purging && all.count { it.first.userId == key.userId } == 1 }
            .count { (key, _) -> runCatching { eraser.erase(key.userId); keys.forget(master, channel, key.clientId) }.getOrDefault(false) }
    }

    /** Returns false when the key no longer exists. */
    fun purge(master: Identity, channel: Channel, key: Identity): Boolean {
        resume(master, channel)
        val userId = key.userId
        synchronized(gate) { if (!purging.add(userId)) throw busy() }
        try {
            requireInactive(master, channel, key)
            stopWork(master, channel, userId)
            synchronized(gate) {
                requireInactive(master, channel, key)
                if (keys.details(master, channel).count { it.first.userId == userId } > 1)
                    throw PurgeRefused(409, "USER_DATA_IN_USE", "Other keys still use this user's data. Forget those keys first, or forget this key without deleting its data.")
                if (busy(userId)) throw busy()
                keys.markPurge(master, channel, key.clientId)
                eraser.erase(userId)
                return keys.forget(master, channel, key.clientId)
            }
        } finally { synchronized(gate) { purging.remove(userId) } }
    }

    private fun requireInactive(master: Identity, channel: Channel, key: Identity) {
        // Only an inactive key's data may be deleted: a revoked or expired key cannot authenticate again.
        val status = keys.status(key)
        if (status != KeyStatus.REVOKED && status != KeyStatus.EXPIRED)
            throw PurgeRefused(409, "KEY_ACTIVE", "Revoke the key or wait for it to expire before deleting its data. Nothing was deleted.")
    }

    /** Cancels the user's work until nothing holds the inference slot or an unfinished run, or fails after the bounded wait. */
    private fun stopWork(master: Identity, channel: Channel, userId: String) {
        val deadline = System.nanoTime() + waitMillis * 1_000_000
        while (true) {
            jobs.adminJobs(master, channel).filter { it["userId"] == userId && it["state"] in setOf(JobState.QUEUED, JobState.RUNNING) }
                .forEach { jobs.adminCancel(master, channel, it["id"] as String) }
            conversations?.stopUser(userId)
            if (!busy(userId)) return
            if (System.nanoTime() >= deadline) throw busy()
            Thread.sleep(pollMillis)
        }
    }

    private fun busy(userId: String): Boolean = jobs.scheduler.holdsWork(userId) || conversations?.busyFor(userId) == true
    private fun busy() = PurgeRefused(409, "USER_BUSY", "This user's requests are still running or the user's data is being deleted. Nothing was deleted; try again in a moment.")
}
