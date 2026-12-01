package nodellm.core

/** Transient refusals are retried until the wait ends; real load errors are final; one wake runs at a time. */
fun main() {
    val descriptor = ModelDescriptor("llama", "A", "Q4_K_M", listOf("text"), 4096, 1000, layers = 2, keyDimensions = 64, valueDimensions = 64, kvHeads = 1)
    val a = LocalModel("id-a", "model-a.gguf", "A", 1000, "sha", descriptor, 0)
    val values = mutableMapOf("last-model-file" to "model-a.gguf")
    val memory = RememberedModel(object : RememberedModel.Store {
        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String?): Boolean { if (value == null) values.remove(key) else values[key] = value; return true }
    })
    class Harness(var busyPolls: Int = 0) {
        var now = 0L
        val loads = mutableListOf<LocalModel>()
        val failures = mutableListOf<String>()
        val logs = mutableListOf<String>()
        var loaded = false
        var pending: (() -> Unit)? = null
        val transientMessage = "node busy"
        fun wake(loadAttempt: (LocalModel) -> Unit, waitMillis: Long = 10_000): ParkedModelWake = ParkedModelWake(memory, { listOf(a) },
            { busyPolls > 0 && busyPolls-- > 0 }, { pending = it }, { model -> loads += model; loadAttempt(model) },
            { failures += it }, { logs += it }, transient = { it is IllegalStateException && it.message == transientMessage },
            loaded = { loaded }, waitMillis = waitMillis, clock = { now }, pause = { now += it * 1_000_000 })
        fun run() { val work = pending; pending = null; work?.invoke() }
    }

    // A refused switch clears on the next try: the remembered model loads and nothing is reported.
    Harness().apply {
        var refuse = 2
        wake({ if (refuse-- > 0) throw IllegalStateException(transientMessage) }).wake(); run()
        check(loads.size == 3 && failures.isEmpty()) { "transient retry: loads=${loads.size} failures=$failures" }
    }
    // A refusal that never clears ends with the reason once the wait is over, not at the first refusal.
    Harness().apply {
        wake({ throw IllegalStateException(transientMessage) }, waitMillis = 1_000).wake(); run()
        check(failures.single().contains("could not be loaded: node busy")) { "transient timeout: $failures" }
        check(loads.size > 1 && now >= 1_000L * 1_000_000) { "retried until the wait ended: loads=${loads.size}" }
    }
    // A real load error is final at once.
    Harness().apply {
        wake({ error("out of memory") }).wake(); run()
        check(loads.size == 1 && failures.single().contains("out of memory")) { "final error: loads=${loads.size} $failures" }
    }
    // A load running when the wake starts: the request waits for it, then loads the remembered model once.
    Harness(busyPolls = 3).apply {
        wake({ }).wake(); run()
        check(loads.size == 1 && failures.isEmpty() && logs.any { it.contains("model change is running") }) { "busy then load: $logs $failures" }
    }
    // A load running when the wake starts, and a model loaded by then: the owner's choice is left alone.
    Harness(busyPolls = 3).apply {
        loaded = true
        wake({ error("must not load") }).wake(); run()
        check(loads.isEmpty() && failures.isEmpty() && logs.any { it.contains("loaded meanwhile") }) { "busy then loaded: $logs" }
    }
    // Two wakes at once start one attempt; the second joins the first.
    Harness().apply {
        val wakeTwice = wake({ })
        wakeTwice.wake(); wakeTwice.wake()
        check(pending != null && logs.any { it.contains("already running") }) { "second wake must join" }
        run()
        check(loads.size == 1) { "one load for two wakes: ${loads.size}" }
        wakeTwice.wake(); run()
        check(loads.size == 2) { "a later wake starts again once the first finished" }
    }
    println("Parked wake retry checks passed: transient refusals retry, the wait ends with the reason, real errors are final, one wake at a time")
}
