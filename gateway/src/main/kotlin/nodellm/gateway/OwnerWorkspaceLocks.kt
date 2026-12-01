package nodellm.gateway

import java.util.concurrent.ConcurrentHashMap

/** Reentrant serialization per owner. A client import must not hold up the master workspace. */
internal class OwnerWorkspaceLocks {
    private val locks=ConcurrentHashMap<String,Any>()
    fun <T> withOwner(user: String,body: ()->T): T = synchronized(locks.computeIfAbsent(user) { Any() }) { body() }
}
