package nodellm.gateway

import nodellm.core.*

/** A queued scheduler job without engine state must fail without ending the inference worker. */
fun main() {
    val keys = KeyRegistry()
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    val issued = keys.issue(master, Channel.NATIVE, "reader", Scopes.user)
    val reader = keys.authenticate(issued.secret)!!
    JobEngine(PriorityScheduler(QueuePolicy(keys::priority)), null).use { engine ->
        // Bypasses JobEngine.submit on purpose: no work entry exists for this queued job.
        val orphan = engine.scheduler.submit(reader, Endpoints.CHAT_COMPLETIONS)
        engine.expire()
        // A dead worker would leave the orphan queued and this wait would time out.
        awaitConversationCheck { !engine.scheduler.live(orphan.id) }
    }
    println("Job orphan checks passed: a queued job without engine state fails and the worker keeps running")
}
