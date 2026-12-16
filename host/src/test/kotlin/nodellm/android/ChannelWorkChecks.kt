package nodellm.android

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import nodellm.core.ChannelWork

fun main() {
    val dead = Executors.newSingleThreadExecutor().apply { shutdownNow() }
    val rejected = AtomicInteger()
    ChannelWork(dead).use { work ->
        check(!work.submit({ true }, { rejected.incrementAndGet() }) { error("Rejected body ran") })
        check(rejected.get() == 1)
    }
    val executor = Executors.newSingleThreadExecutor()
    val started = CountDownLatch(1); val release = CountDownLatch(1); val drained = CountDownLatch(1)
    val pageActive = AtomicBoolean(true); val executed = AtomicInteger(); val discarded = AtomicInteger()
    executor.execute { started.countDown(); release.await() }
    check(started.await(2,TimeUnit.SECONDS))
    ChannelWork(executor).use { work ->
        check(work.submit({ pageActive.get() }, discarded = { discarded.incrementAndGet() }) { executed.incrementAndGet() })
        pageActive.set(false);release.countDown();executor.execute { drained.countDown() }
        check(drained.await(2,TimeUnit.SECONDS));check(executed.get()==0);check(discarded.get()==1)
    }
    repeat(50) {
        val pool=Executors.newFixedThreadPool(2)
        val work=ChannelWork(pool);val go=CountDownLatch(1);val errors=java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val submitter=Thread { try { go.await();repeat(100) { work.submit({ true }) { Unit } } } catch(error:Throwable){errors+=error} }
        val closer=Thread { try { go.await();work.close() } catch(error:Throwable){errors+=error} }
        submitter.start();closer.start();go.countDown();submitter.join(3000);closer.join(3000)
        check(!submitter.isAlive&&!closer.isAlive&&errors.isEmpty()) { errors.toString() }
        check(!work.submit({ true }) { error("Work admitted after close") });work.close()
    }
    println("Channel lifecycle passed: observed terminated-executor rejection, stale-page queued work discarded, 5000 submit/close race admissions, idempotent close")
}
