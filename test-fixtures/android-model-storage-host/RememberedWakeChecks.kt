package nodellm.android

import java.io.File
import nodellm.core.*

/**
 * Real ModelStorage on JVM with the fixture runtime: the boot restore remembers the model, an unload keeps the memory,
 * a parked-request wake loads it again, and an interrupted or failed load never leaves the load marker behind.
 */
/** Outcome of one restore after a load that began at 1000 ms and was then ended by the platform, as [exits] describe it. */
private data class RestoreAfterLoad(val restored: Boolean, val loads: Int, val notice: String?, val marker: InterruptedLoad?, val streak: Int)

fun main(args: Array<String>) {
    val root = File(args.single()).also { check(it.mkdir()) }
    val failures = mutableListOf<String>()
    fun expect(ok: Boolean, message: String) { if (!ok) failures += message }
    val numbers = mapOf("context_length" to 4096L, "block_count" to 2L, "attention.head_count" to 4L, "attention.head_count_kv" to 1L,
        "attention.key_length" to 64L, "attention.value_length" to 64L, "embedding_length" to 256L)
    /** A registered model file in a fresh fixture node; [preferences] simulates the state a previous process left behind. */
    fun fixture(name: String, accept: Boolean = true): Pair<NodeRuntime, LocalModel> {
        val node = NodeRuntime(File(root, name).also { check(it.mkdir()) })
        val files = node.modelStorage.registry.directory.also { check(it.mkdir()) }
        val file = File(files, "model-00000000-0000-4000-8000-000000000003.gguf")
        ContextGgufFixture.write(file, numbers, 1_000_000L)
        val record = node.modelStorage.registry.register(file, "Small fixture")
        node.context.manager.available = 4096L shl 20
        node.backend.acceptLoads = accept
        return node to record
    }
    fun restoreAfterLoad(name: String, exits: List<ProcessExit>?, priorInterruptions: Int = 0): RestoreAfterLoad =
        fixture(name).let { (node, record) -> node.use {
            node.preferences.values["model-file"] = record.fileName
            node.exitHistory.exits = exits
            repeat(priorInterruptions) { node.loadMarker.begin(record.fileName, 0L); node.loadMarker.takeInterrupted(record.fileName) }
            node.loadMarker.begin(record.fileName, 1_000L)
            val restored = node.modelStorage.restore()
            RestoreAfterLoad(restored, node.backend.nativeLoads, node.modelStorage.loadNotice, node.loadMarker.interrupted(), node.loadMarker.interruptions(record.fileName))
        } }
    fun parkedWake(node: NodeRuntime, failures: MutableList<String>, logs: MutableList<String>) = ParkedModelWake(node.remembered,
        { node.modelStorage.registry.list() }, { false }, { it() }, { node.modelStorage.load(it.id) }, { failures += it }, { logs += it })

    // Boot restore of the last model (no load() ran in this process) must remember it, so a later wake knows the choice.
    fixture("restore").let { (node, record) -> node.use {
        node.preferences.values["model-file"] = record.fileName
        node.preferences.values["model-name"] = "Small fixture"
        expect(node.modelStorage.restore() && node.backend.nativeLoads == 1, "restore did not load")
        expect(node.remembered.fileName() == record.fileName, "restore did not remember: ${node.remembered.fileName()}")
        // Unload keeps the memory for the parked request; the wake loads it again.
        node.modelStorage.unload()
        expect(node.remembered.target(node.modelStorage.registry.list())?.id == record.id, "unload forgot the remembered model")
        val logs = mutableListOf<String>(); val reported = mutableListOf<String>()
        parkedWake(node, reported, logs).wake()
        expect(node.backend.nativeLoads == 2 && node.backend.loadedFile?.name == record.fileName && reported.isEmpty(),
            "wake after unload: loads=${node.backend.nativeLoads} reported=$reported logs=$logs")
        expect(node.loadMarker.interrupted() == null, "marker left after a finished load")
    } }

    // Nothing was ever chosen: the parked request is ended with the reason, not left to time out.
    fixture("never-chosen").let { (node, _) -> node.use {
        val reported = mutableListOf<String>(); val logs = mutableListOf<String>()
        parkedWake(node, reported, logs).wake()
        expect(node.backend.nativeLoads == 0 && reported == listOf(ParkedModelWake.NO_REMEMBERED_MODEL), "never chosen: $reported")
    } }

    // Before API 30 the cause is unknown: an interrupted load is skipped and the notice says only that it was interrupted.
    restoreAfterLoad("interrupted", null).let {
        expect(!it.restored && it.loads == 0 && it.notice?.contains("was interrupted") == true, "unknown cause: $it")
        expect(it.marker == null, "marker not cleared after the skip")
    }
    // Exits are matched by time: a memory kill before this load began does not block it.
    restoreAfterLoad("old-kill", listOf(ProcessExit(500L, ExitReason.LOW_MEMORY), ProcessExit(1_500L, ExitReason.USER_STOPPED))).let {
        expect(it.restored && it.loads == 1 && it.notice == null, "old memory kill blocked the load: $it")
        expect(it.streak == 0, "a finished load kept its interruption count: ${it.streak}")
    }
    restoreAfterLoad("oom", listOf(ProcessExit(1_500L, ExitReason.LOW_MEMORY))).let {
        expect(!it.restored && it.loads == 0 && it.notice?.contains("out of memory") == true, "memory kill: $it")
    }
    restoreAfterLoad("crash", listOf(ProcessExit(1_500L, ExitReason.CRASH))).let {
        expect(!it.restored && it.loads == 0 && it.notice?.contains("crashed") == true, "crash: $it")
    }
    restoreAfterLoad("stopped", listOf(ProcessExit(1_500L, ExitReason.USER_STOPPED))).let {
        expect(it.restored && it.loads == 1, "user stop was not retried: $it")
    }
    restoreAfterLoad("repeated", listOf(ProcessExit(1_500L, ExitReason.PACKAGE_UPDATED)), priorInterruptions = 1).let {
        expect(!it.restored && it.loads == 0 && it.notice?.contains("twice in a row") == true, "second interruption was retried: $it")
    }

    // A load the runtime refuses clears its marker too, so only a kill leaves one behind.
    fixture("refused", accept = false).let { (node, record) -> node.use {
        expect(runCatching { node.modelStorage.load(record.id) }.isFailure, "refused load reported success")
        expect(node.loadMarker.interrupted() == null, "refused load left its marker")
    } }

    val report = "Remembered wake checks: restore remembers, unload keeps the choice, wake reloads it, interrupted loads are classified by exit, failed loads leave no marker"
    check(failures.isEmpty()) { "Remembered wake regressions:\n${failures.joinToString("\n")}" }
    println(report)
}
