package nodellm.android
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
fun main(args: Array<String>) {
    Thread.setDefaultUncaughtExceptionHandler { _, _ -> Observed.uncaught.incrementAndGet(); Observed.finished.countDown() }
    val node = NodeRuntime(); val service = android.app.Service(); val entered = CountDownLatch(1); val release = CountDownLatch(1)
    if (args.single() in setOf("create-fault", "start-fault")) {
        if (args.single() == "create-fault") Thread.failConstruction.set(1) else Thread.failStart.set(1)
        node.exitListener = { Observed.exits.incrementAndGet(); Unit }
        runCatching { NodeShutdown.perform(service, node) }
        NodeShutdown.perform(service, node)
        Observed.finished.await(2, TimeUnit.SECONDS)
    } else if (args.single() == "duplicate") {
        Observed.finished = CountDownLatch(2)
        node.exitListener = { Observed.exits.incrementAndGet(); entered.countDown(); release.await(2, TimeUnit.SECONDS); Unit }
        NodeShutdown.perform(service, node); check(entered.await(2, TimeUnit.SECONDS))
        NodeShutdown.perform(service, node); release.countDown()
        Observed.finished.await(2, TimeUnit.SECONDS)
    } else {
        node.exitListener = { Observed.exits.incrementAndGet(); throw IllegalStateException("synthetic UI listener fault") }
        NodeShutdown.perform(service, node); check(Observed.finished.await(2, TimeUnit.SECONDS))
    }
    check(Observed.kills.get() == 1 && Observed.closes.get() == 3 && Observed.browserCloses.get() == 1 && Observed.flushes.get() == 1 && Observed.uncaught.get() == 0) { "Shutdown did not complete exactly once" }
    check(Observed.speechCloses.get() == 1 && Observed.ttsCloses.get() == 1) { "Speech and voice engines must each close exactly once on shutdown" }
    println("{\"case\":\"${args.single()}\",\"exits\":${Observed.exits.get()},\"componentCloses\":${Observed.closes.get()},\"browserSessionCloses\":${Observed.browserCloses.get()},\"speechEngineCloses\":${Observed.speechCloses.get()},\"ttsEngineCloses\":${Observed.ttsCloses.get()},\"kills\":${Observed.kills.get()},\"uncaught\":${Observed.uncaught.get()}}")
}
