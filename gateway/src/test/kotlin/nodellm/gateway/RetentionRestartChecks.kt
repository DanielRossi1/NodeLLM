package nodellm.gateway

import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Abrupt exits affect only a child JVM and the UUID host fixture, never the phone or any server. */
fun main(arguments: Array<String>) {
    if (arguments.isNotEmpty()) {
        require(arguments.size == 4)
        val root = File(arguments[0]); val owner = arguments[1]; val id = arguments[2]; val target = arguments[3].toInt()
        var committed = 0
        val store = ConversationStore(root, ConversationFiles { _, step ->
            if (step == "committed" && ++committed == target) Runtime.getRuntime().halt(77)
        })
        store.admit(owner, id, mapOf("id" to id, "state" to "WAITING_APPROVAL", "createdAt" to 101L), emptySet())
        error("Expected the isolated JVM to exit at the requested rename boundary")
    }
    for (target in 1..3) RetentionFixture().use { f ->
        val id = UUID.randomUUID().toString()
        val process = ProcessBuilder(File(System.getProperty("java.home"), "bin/java").absolutePath,
            "-Djava.io.tmpdir=${File("build/tmp").absolutePath}", "-cp", System.getProperty("java.class.path"),
            "nodellm.gateway.RetentionRestartChecksKt", f.root.absolutePath, f.owner, id, target.toString()).inheritIO().start()
        if (!process.waitFor(20, TimeUnit.SECONDS)) { process.destroyForcibly(); error("Isolated restart fixture timed out") }
        check(process.exitValue() == 77)
        val restored = ConversationStore(f.root)
        check(f.ids(restored) == if (target == 3) f.ids.drop(1).toSet() + id else f.ids.toSet())
        f.originals()
        val recovered = restored.read(f.owner, id)
        check(if (target == 3) recovered!!.get("state").asString == "INTERRUPTED" else recovered == null)
        // This independent newer write must survive subsequent recovery of pending/retired IDs.
        restored.save(f.owner, f.ids.last(), f.row(f.ids.last(), 999))
        val current = f.directory.resolve("${f.ids.last()}.json").readBytes()
        f.admit(restored)
        check(f.directory.resolve("${f.ids.last()}.json").readBytes().contentEquals(current))
        check(f.directory.listFiles()!!.count { it.extension == "json" } == 100)
    }
    println("Retention restart passed: 3 real isolated JVM exits/reopens, 100 retained snapshots, committed wait becomes INTERRUPTED, latest independent bytes preserved; no server/tool/model replay")
}
