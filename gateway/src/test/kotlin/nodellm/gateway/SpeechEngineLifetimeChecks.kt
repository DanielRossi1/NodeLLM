package nodellm.gateway

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lifetime of the native speech handle and of the engine holder, with fakes only: a handle is never freed under a call in
 * flight, close interrupts the call first, a closed guard refuses calls, and a holder closed during a load never keeps the
 * engine it created. Ordering is forced with latches; a wait for a blocked close polls a lock state, not the clock.
 */
fun main() {
    guardRefusesCallsBeforeLoadAndAfterClose()
    guardReplaceFreesThePreviousHandle()
    guardReplaceAfterCloseFreesTheNewHandle()
    guardCloseWaitsForTheCallInFlight()
    holderAcquireStillLoadsOnce()
    holderRefusesAcquireAfterClose()
    holderClosesEngineCreatedWhileClosing()
    println("Speech engine lifetime checks passed: guarded handle use, replace, close waits for in-flight calls, closed holder refuses and closes late engines")
}

private fun awaitTrue(what: String, condition: () -> Boolean) {
    var spins = 0L
    while (!condition()) {
        spins++
        check(spins < 2_000_000_000L) { "timed out waiting for: $what" }
        Thread.onSpinWait()
    }
}

private fun guardWith(freed: MutableList<Long>, interrupts: MutableList<Long>) =
    NativeHandleGuard(free = { freed += it }, interrupt = { interrupts += it })

private fun guardRefusesCallsBeforeLoadAndAfterClose() {
    val freed = CopyOnWriteArrayList<Long>()
    val guard = guardWith(freed, CopyOnWriteArrayList())
    val notLoaded = runCatching { guard.use { it } }.exceptionOrNull()
    check(notLoaded is IllegalStateException && notLoaded.message == NativeHandleGuard.NOT_LOADED_MESSAGE) { "use before any handle: $notLoaded" }
    guard.replace(5L)
    check(guard.use { it } == 5L) { "use runs with the installed handle" }
    guard.close()
    check(freed == listOf(5L)) { "close frees the installed handle once" }
    val afterClose = runCatching { guard.use { it } }.exceptionOrNull()
    check(afterClose is IllegalStateException && afterClose.message == NativeHandleGuard.CLOSED_MESSAGE) { "use after close: $afterClose" }
    guard.close()
    check(freed == listOf(5L)) { "a second close frees nothing" }
    guard.interruptInFlight()
}

private fun guardReplaceFreesThePreviousHandle() {
    val freed = CopyOnWriteArrayList<Long>()
    val guard = guardWith(freed, CopyOnWriteArrayList())
    guard.replace(1L)
    var installedSeen = 0L
    guard.replace(2L) { installedSeen = guard.use { it } }
    check(installedSeen == 2L) { "installed callback sees the new handle" }
    check(freed == listOf(1L)) { "replace frees the previous handle, got $freed" }
    check(guard.use { it } == 2L)
    guard.close()
    check(freed == listOf(1L, 2L)) { "close frees the replacement, got $freed" }
}

private fun guardReplaceAfterCloseFreesTheNewHandle() {
    val freed = CopyOnWriteArrayList<Long>()
    val guard = guardWith(freed, CopyOnWriteArrayList())
    guard.close()
    val refused = runCatching { guard.replace(9L) }.exceptionOrNull()
    check(refused is IllegalStateException && refused.message == NativeHandleGuard.CLOSED_MESSAGE) { "replace after close refused" }
    check(freed == listOf(9L)) { "a handle that arrives after close is freed at once, got $freed" }
}

private fun guardCloseWaitsForTheCallInFlight() {
    val freed = CopyOnWriteArrayList<Long>()
    val interrupts = CopyOnWriteArrayList<Long>()
    val guard = guardWith(freed, interrupts)
    guard.replace(7L)
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val user = Thread { guard.use { entered.countDown(); check(release.await(10, TimeUnit.SECONDS)) } }
    user.start()
    check(entered.await(10, TimeUnit.SECONDS)) { "call did not start" }
    val closer = Thread { guard.close() }
    closer.start()
    awaitTrue("close to queue behind the call") { guard.exclusiveWaiterQueued() }
    check(interrupts == listOf(7L)) { "close interrupts the call in flight first, got $interrupts" }
    check(freed.isEmpty()) { "close must not free the handle while a call holds it, freed $freed" }
    release.countDown()
    user.join(10_000)
    closer.join(10_000)
    check(!user.isAlive && !closer.isAlive) { "call and close both finish" }
    check(freed == listOf(7L)) { "the handle is freed exactly once after the call, got $freed" }
    check(runCatching { guard.use { it } }.isFailure) { "use after the waited close is refused" }
}

private class LifetimeEngine : SpeechToText {
    override val loaded: SpeechModelInfo? = null
    val closes = AtomicInteger()
    override fun transcribe(pcm: FloatArray, sampleRate: Int, language: String?, translate: Boolean): Transcription = error("unused")
    override fun cancel() {}
    override fun close() { closes.incrementAndGet() }
}

/** Timers do nothing: the holder's idle behaviour is covered by SpeechResidencyChecks. */
private object NoTimers : DelayedTasks {
    override fun after(delayMillis: Long, task: () -> Unit): () -> Unit = {}
}

private fun holderFor(create: (String) -> SpeechToText) = SpeechEngineHolder(
    library = { null }, modelPath = { "/models/ggml-fake.bin" }, exists = { true }, create = create, tasks = NoTimers)

private fun holderAcquireStillLoadsOnce() {
    val created = AtomicInteger()
    val engine = LifetimeEngine()
    holderFor { created.incrementAndGet(); engine }.use { holder ->
        check(holder.acquire() === engine && holder.acquire() === engine)
        check(created.get() == 1) { "a resident engine is reused, created ${created.get()}" }
    }
    check(engine.closes.get() == 1) { "holder close closes the resident engine once, closed ${engine.closes.get()}" }
}

private fun holderRefusesAcquireAfterClose() {
    val created = AtomicInteger()
    val holder = holderFor { created.incrementAndGet(); LifetimeEngine() }
    holder.close()
    val refused = runCatching { holder.acquire() }.exceptionOrNull()
    check(refused is IllegalStateException && refused.message == SpeechEngineHolder.CLOSED) { "acquire after close refused: $refused" }
    check(created.get() == 0) { "no engine is created after close" }
}

private fun holderClosesEngineCreatedWhileClosing() {
    val entered = CountDownLatch(1)
    val gate = CountDownLatch(1)
    val engine = LifetimeEngine()
    val holder = holderFor { entered.countDown(); check(gate.await(10, TimeUnit.SECONDS)); engine }
    var outcome: Throwable? = null
    val loader = Thread { outcome = runCatching { holder.acquire() }.exceptionOrNull() }
    loader.start()
    check(entered.await(10, TimeUnit.SECONDS)) { "load did not start" }
    holder.close()
    gate.countDown()
    loader.join(10_000)
    check(!loader.isAlive) { "loader finishes" }
    check(outcome is IllegalStateException && outcome?.message == SpeechEngineHolder.CLOSED) { "a load that finishes after close is refused, got $outcome" }
    check(engine.closes.get() == 1) { "the engine created during close is closed, closed ${engine.closes.get()}" }
    check(!holder.residency().loaded) { "no engine stays resident after close" }
}
