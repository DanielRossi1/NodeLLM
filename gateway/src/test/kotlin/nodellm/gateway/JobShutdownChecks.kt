package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

private fun awaitShutdown(condition:()->Boolean) {
    val end=System.nanoTime()+5_000_000_000L
    while(!condition()) { check(System.nanoTime()<end) { "Shutdown fixture timed out" };Thread.sleep(2) }
}
fun main() {
    val completedOwner=Identity("completed","first",Role.USER,Scopes.user)
    val runningOwner=completedOwner.copy(userId="running",clientId="second")
    val queuedOwner=completedOwner.copy(userId="queued",clientId="third")
    val scopedOwner=queuedOwner.copy(userId="scoped",clientId="fourth",scopes=setOf("inference:submit"))
    val entered=CountDownLatch(1);val cancellation=CountDownLatch(1);val release=CountDownLatch(1)
    val calls=AtomicInteger();val backendCloses=AtomicInteger();val closeError=AtomicReference<Throwable?>();val done=CountDownLatch(1)
    val settlements=java.util.concurrent.ConcurrentHashMap<String,MutableList<GenerationOutcome?>>()
    val backend=object:InferenceBackend {
        override val models=listOf(ModelCapabilities("fixture",true))
        override fun generate(model:String,messages:List<ChatMessage>,parameters:GenerationParameters,
                              cancelled:()->Boolean,onText:(String)->Unit):GenerationOutcome {
            calls.incrementAndGet()
            if(messages.single().content=="completed") { onText("done");return GenerationOutcome(FinishReason.STOP,2,1) }
            onText("partial");entered.countDown()
            while(!cancelled())LockSupport.parkNanos(1_000_000)
            cancellation.countDown()
            while(true) { try { check(release.await(5,TimeUnit.SECONDS));break } catch(_:InterruptedException) { } }
            onText("late must not append");return GenerationOutcome(FinishReason.STOP,7,3)
        }
        override fun close() { backendCloses.incrementAndGet() }
    }
    val engine=JobEngine(PriorityScheduler(QueuePolicy()),backend,admission={identity,_->TokenLease { outcome ->
        settlements.computeIfAbsent(identity.userId) { java.util.Collections.synchronizedList(mutableListOf()) }.add(outcome)
    }})
    var closer:Thread?=null
    fun request(text:String)=GenerationRequest(listOf(ChatMessage("user",text)),"fixture",GenerationParameters(8))
    try {
        val completed=engine.submit(completedOwner,request("completed"));awaitShutdown { engine.idle() }
        val running=engine.submit(runningOwner,request("running"));check(entered.await(5,TimeUnit.SECONDS))
        val queued=engine.submit(queuedOwner,request("queued"));val scoped=engine.submit(scopedOwner,request("scoped"))
        closer=Thread { try { engine.close() } catch(error:Throwable) { closeError.set(error) } finally { done.countDown() } }.apply { start() }
        check(cancellation.await(5,TimeUnit.SECONDS))
        check(!engine.idle() && done.count==1L && backendCloses.get()==0)
        check(engine.result(queuedOwner,queued.id)?.get("state")==JobState.INTERRUPTED) { "Queued job not interrupted by shutdown" }
        check(engine.result(scopedOwner,scoped.id)==null)
        check(!engine.scheduler.live(scoped.id))
        check(settlements["queued"]?.single()==GenerationOutcome(FinishReason.CANCELLED,0,0))
        check(settlements["scoped"]?.single()==GenerationOutcome(FinishReason.CANCELLED,0,0))
        val pending=engine.awaitUpdate(runningOwner,running.id,0,0)!!
        check(pending.state==JobState.INTERRUPTED && pending.text=="partial" && pending.nextOffset==7)
        check(pending.error?.contains("service stopped")==true)
        val prior=engine.awaitUpdate(completedOwner,completed.id,0,0)!!
        check(prior.state==JobState.COMPLETED && prior.text=="done" && prior.outcome?.reason==FinishReason.STOP)
        check(runCatching { engine.submit(queuedOwner,request("replay")) }.isFailure)
        release.countDown();check(done.await(5,TimeUnit.SECONDS));check(closeError.get()==null)
        val result=engine.result(runningOwner,running.id)!!
        check(result["state"]==JobState.INTERRUPTED && result["output"]=="partial" && result["deadlineExceeded"]==false)
        check(result["outcome"]==GenerationOutcome(FinishReason.CANCELLED,7,3))
        check(settlements["running"]?.single()==GenerationOutcome(FinishReason.CANCELLED,7,3))
        check(settlements["completed"]?.single()==GenerationOutcome(FinishReason.STOP,2,1))
        check(calls.get()==2 && engine.idle() && backendCloses.get()==1)
        engine.close();check(backendCloses.get()==1)
    } finally { release.countDown();closer?.join(6000);engine.close() }
    checkSettlementFailure()
    checkUncooperativeShutdown()
    println("Job shutdown passed: queued refunds once, scope preserved, running slot until return, partial/late output, completed polling, actual counters, no replay and idempotent backend close")
}

private fun checkSettlementFailure() {
    val owner=Identity("running","one",Role.USER,Scopes.user)
    val bad=owner.copy(userId="failed-settlement",clientId="two")
    val good=owner.copy(userId="good-settlement",clientId="three")
    val cancelled=owner.copy(userId="cancelled",clientId="four")
    val entered=CountDownLatch(1);val counts=java.util.concurrent.ConcurrentHashMap<String,AtomicInteger>()
    val backend=object:InferenceBackend {
        override val models=listOf(ModelCapabilities("fixture",true))
        override fun generate(model:String,messages:List<ChatMessage>,parameters:GenerationParameters,
                              cancelled:()->Boolean,onText:(String)->Unit):GenerationOutcome {
            entered.countDown()
            while(!cancelled()) { try { Thread.sleep(1) } catch(_:InterruptedException) { } }
            return GenerationOutcome(FinishReason.CANCELLED,1,0)
        }
        override fun close()=Unit
    }
    val engine=JobEngine(PriorityScheduler(QueuePolicy()),backend,admission={identity,_->TokenLease {
        counts.computeIfAbsent(identity.userId) { AtomicInteger() }.incrementAndGet()
        if(identity==bad)error("Injected token storage failure")
    }})
    val request=GenerationRequest(listOf(ChatMessage("user","fixture")),"fixture",GenerationParameters(8))
    try {
        engine.submit(owner,request);check(entered.await(5,TimeUnit.SECONDS))
        val failed=engine.submit(bad,request);val queued=engine.submit(good,request);val prior=engine.submit(cancelled,request)
        check(engine.cancel(cancelled,prior.id))
        engine.close();engine.close()
        check(counts.values.all { it.get()==1 } && counts.size==4)
        check(engine.result(bad,failed.id)?.get("state")==JobState.INTERRUPTED)
        check(engine.result(bad,failed.id)?.get("error")=="The service stopped; token usage could not be saved.")
        check(engine.result(good,queued.id)?.get("outcome")==GenerationOutcome(FinishReason.CANCELLED,0,0))
        check(engine.result(cancelled,prior.id)?.get("state")==JobState.CANCELLED)
    } finally { engine.close() }
}

private fun checkUncooperativeShutdown() {
    val owner=Identity("held","fixture",Role.USER,Scopes.user)
    val entered=CountDownLatch(1);val release=CountDownLatch(1);val closed=AtomicInteger()
    val backend=object:InferenceBackend {
        override val models=listOf(ModelCapabilities("held",true))
        override fun generate(model:String,messages:List<ChatMessage>,parameters:GenerationParameters,
                              cancelled:()->Boolean,onText:(String)->Unit):GenerationOutcome {
            entered.countDown()
            while(true) { try { release.await();break } catch(_:InterruptedException) { } }
            onText("late");return GenerationOutcome(FinishReason.STOP,4,2)
        }
        override fun close() { closed.incrementAndGet() }
    }
    val engine=JobEngine(PriorityScheduler(QueuePolicy()),backend)
    try {
        val job=engine.submit(owner,GenerationRequest(listOf(ChatMessage("user","held")),"held",GenerationParameters(8)))
        check(entered.await(5,TimeUnit.SECONDS))
        val error=runCatching { engine.close() }.exceptionOrNull()
        check(error is IllegalStateException && error.message=="Inference worker did not stop; backend remains owned")
        check(closed.get()==0 && !engine.idle())
        check(engine.result(owner,job.id)?.get("state")==JobState.INTERRUPTED)
        release.countDown();awaitShutdown { engine.idle() };engine.close();engine.close()
        check(closed.get()==1 && engine.result(owner,job.id)?.get("output")=="")
    } finally { release.countDown();engine.close() }
}
