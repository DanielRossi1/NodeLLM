package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

fun queuedAuthorizationChecks() {
    val master = Identity("master","native",Role.MASTER,Scopes.user)
    val keys = KeyRegistry()
    val key = keys.issue(master,Channel.NATIVE,"queued-refund",Scopes.user,ClientSettings(maximumTokens=16,dailyTokenLimit=16))
    val user = keys.authenticate(key.secret)!!
    val entered = CountDownLatch(1); val release = CountDownLatch(1); val calls = AtomicInteger()
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("test",true,contextSize=128))
        override fun generate(model: String,messages: List<ChatMessage>,parameters: GenerationParameters,
                              cancelled: () -> Boolean,onText: (String)->Unit): GenerationOutcome {
            calls.incrementAndGet(); entered.countDown(); check(release.await(5,TimeUnit.SECONDS))
            return GenerationOutcome(FinishReason.STOP,1,1)
        }
        override fun close() = Unit
    }
    val engine = JobEngine(PriorityScheduler(QueuePolicy()),backend,{ it == master || keys.active(it) },
        admission={ actor,request -> if (actor == master) TokenLease {} else keys.reserve(actor,request.parameters.maximumTokens) })
    try {
        val request = GenerationRequest(listOf(ChatMessage("user","Test")),null,GenerationParameters(16))
        engine.submit(master,request); check(entered.await(5,TimeUnit.SECONDS))
        val queued = engine.submit(user,request)
        check(engine.result(user,queued.id)?.get("state") == JobState.QUEUED)
        keys.suspend(master,Channel.NATIVE,user.clientId,true); release.countDown()
        val deadline = System.nanoTime()+5_000_000_000L
        while (engine.result(user,queued.id)?.get("state") != JobState.FAILED) { check(System.nanoTime()<deadline); Thread.sleep(5) }
        check(calls.get() == 1)
        val usage = keys.details(master,Channel.NATIVE).single().second
        check(usage.usedTokens == 0L && usage.completionTokens == 0L && usage.promptTokens == 0L)
        keys.suspend(master,Channel.NATIVE,user.clientId,false)
        val retry = engine.submit(user,request)
        while (engine.result(user,retry.id)?.get("state") != JobState.COMPLETED) { check(System.nanoTime()<deadline); Thread.sleep(5) }
        check(calls.get() == 2)
    } finally { release.countDown(); engine.close() }
    println("Queued authorization checks passed: suspension before execution refunds the lease, retry retains its budget")
}
