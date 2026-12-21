package nodellm.gateway

/** Lazy load inside the job, idle unload, pins, reload on a changed package and the availability codes. */
fun main() {
    // Lazy: nothing is created until acquire; the same engine is returned while the package is unchanged.
    run {
        var created = 0
        val tasks = ManualTasks()
        val holder = TtsEngineHolder({ null }, fakeActiveVoice(), { created++; FakeTts() }, tasks = tasks, idleUnloadMillis = 1234)
        check(created == 0 && !holder.loaded() && holder.unavailable() == null)
        holder.synthesisQueued()
        val engine = holder.acquire()
        check(created == 1 && holder.acquire() === engine && holder.loaded())
        check(tasks.delays.isEmpty()) { "no idle timer while a synthesis is queued" }
        holder.synthesisSettled()
        check(tasks.delays == listOf(1234L)) { "the idle timer arms once nothing holds the engine" }
        tasks.fire()
        check(!holder.loaded() && (engine as FakeTts).closed) { "idle unload closes the engine" }
        holder.synthesisQueued(); holder.acquire(); holder.synthesisSettled()
        check(created == 2) { "a later synthesis reloads" }
        holder.close(); check(tasks.closed && runCatching { holder.acquire() }.isFailure) { "a closed holder refuses to load" }
    }

    // A queued synthesis disarms the timer; a pin keeps the engine until released (counted, released once).
    run {
        val tasks = ManualTasks()
        val holder = TtsEngineHolder({ null }, fakeActiveVoice(), { FakeTts() }, tasks = tasks)
        holder.synthesisQueued(); holder.acquire(); holder.synthesisSettled()
        check(tasks.delays.size == 1)
        val one = holder.pin(); val two = holder.pin()
        check(tasks.delays.isEmpty()) { "pinning disarms the timer" }
        one.close(); one.close()
        check(tasks.delays.isEmpty()) { "a pin is released once; the second pin still holds" }
        two.close()
        check(tasks.delays.size == 1)
        holder.synthesisQueued(); tasks.fire(); check(holder.loaded()) { "a stale timer never unloads while a synthesis is queued" }
        holder.synthesisSettled()
        check(runCatching { holder.synthesisSettled() }.isFailure) { "settling without queueing is a bug" }
        holder.close()
    }

    // A changed selection (another package id) closes the old engine and builds the new one; keepLoaded overrides the timer.
    run {
        var id = "00000000-0000-0000-0000-000000000001"
        val made = mutableListOf<FakeTts>()
        val active = object : ActiveTtsModel { override fun current() = fakeActiveVoice().current()?.copy(id = id) }
        var keep = true
        val tasks = ManualTasks()
        val holder = TtsEngineHolder({ null }, active, { FakeTts().also { made += it } }, tasks = tasks, keepLoaded = { keep })
        holder.synthesisQueued(); val first = holder.acquire(); holder.synthesisSettled()
        check(tasks.delays.isEmpty()) { "keepLoaded suppresses the idle timer" }
        id = "00000000-0000-0000-0000-000000000002"
        val second = holder.acquire()
        check(first !== second && made.size == 2 && made[0].closed && !made[1].closed) { "package change swaps the engine" }
        keep = false; holder.synthesisQueued(); holder.synthesisSettled(); tasks.fire()
        check(!holder.loaded()) { "without keepLoaded the timer unloads" }
        holder.close()
    }

    // Availability: library error, starting, no model, and acquire refusing with the actionable reason.
    run {
        val absent = TtsEngineHolder({ null }, fakeActiveVoice(present = { false }), { FakeTts() }, tasks = ManualTasks())
        check(absent.unavailableCode() == "NO_MODEL" && absent.unavailable() == TtsEngineHolder.NO_MODEL && absent.selection() == null)
        check(runCatching { absent.acquire() }.exceptionOrNull()?.message == TtsEngineHolder.NO_MODEL)
        val booting = TtsEngineHolder({ null }, fakeActiveVoice(present = { false }), { FakeTts() }, tasks = ManualTasks(), starting = { true })
        check(booting.unavailableCode() == "STARTING")
        val broken = TtsEngineHolder({ "load failed" }, fakeActiveVoice(), { FakeTts() }, tasks = ManualTasks(), starting = { true })
        check(broken.unavailableCode() == "ENGINE_UNAVAILABLE" && broken.unavailable() == TtsEngineHolder.ENGINE_UNAVAILABLE && broken.selection() == null && broken.libraryError() == "load failed")
        check(!TtsEngineHolder.NO_MODEL.contains("oogle") && !TtsEngineHolder.ENGINE_UNAVAILABLE.contains("oogle"))
    }
    println("TtsEngineHolderChecks passed")
}
