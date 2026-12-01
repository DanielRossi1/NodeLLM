package nodellm.gateway

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

private class AttachmentTaskQueue : Executor {
    val tasks = mutableListOf<Runnable>()
    @Synchronized override fun execute(command: Runnable) { tasks += command }
    fun drain(): List<String> = synchronized(this) { tasks.toList().also { tasks.clear() } }.map { it.run(); "ran" }
}

private fun upload(store: AttachmentStore, user: String, bytes: ByteArray, sha: String? = null): String =
    store.create(user, "fixture.txt", bytes.size.toLong(), sha).id.also { store.append(user, it, 0, bytes) }

fun main() { listOf("stress", "stale", "deleted", "checksum", "unsupported", "owner").forEach(::attachmentAdmissionCheck) }

private fun attachmentAdmissionCheck(mode: String) {
    val root = Files.createTempDirectory(Path.of(System.getProperty("java.io.tmpdir")), "attachment-admission-").toFile()
    val store = AttachmentStore(root); val queue = AttachmentTaskQueue(); val service = Attachments(store, executor = queue)
    val user = "fixture-owner"; val text = "Revenue 42"; val bytes = text.toByteArray()
    try {
        when (mode) {
            "race", "stress" -> repeat(if (mode == "stress") 32 else 1) { round ->
                val id = upload(store, user, bytes)
                val count = if (mode == "stress") 8 else 2
                val start = CyclicBarrier(count); val won = AtomicInteger(); val refused = AtomicInteger(); val other = AtomicInteger()
                val callers = List(count) { thread(isDaemon = true) {
                    start.await()
                    runCatching { service.complete(user, id) }.fold({ won.incrementAndGet() }, {
                        if (it is IllegalStateException && it.message == "Upload already finished.") refused.incrementAndGet() else other.incrementAndGet()
                    })
                } }
                callers.forEach { it.join(10000); check(!it.isAlive) { "Own caller deadline" } }
                val scheduled = queue.tasks.size
                val states = queue.tasks.toList().map { it.run(); store.get(user, id)!!.state }; queue.tasks.clear()
                println("mode=$mode round=$round won=$won refused=$refused other=$other queued=$scheduled states=$states")
                check(won.get() == 1 && refused.get() == count - 1 && other.get() == 0 && scheduled == 1)
                check(store.get(user, id)!!.state == "READY" && store.prepared(user, id).readText() == text)
                check(store.delete(user, id))
            }
            "stale" -> {
                val id = upload(store, user, bytes); service.complete(user, id)
                val task = queue.tasks.single(); queue.tasks.clear(); task.run()
                check(store.get(user, id)!!.state == "READY"); task.run()
                println("mode=stale final=${store.get(user, id)!!.state}")
                check(store.get(user, id)!!.state == "READY" && store.prepared(user, id).readText() == text)
            }
            "deleted" -> {
                val id = upload(store, user, bytes); service.complete(user, id); check(store.delete(user, id)); queue.drain()
                check(store.get(user, id) == null && !store.original(user, id).parentFile.exists())
            }
            "checksum", "unsupported" -> {
                val id = upload(store, user, if (mode == "unsupported") byteArrayOf(0, 1) else bytes,
                    if (mode == "checksum") "0".repeat(64) else null)
                check(service.complete(user, id).state == "FAILED" && queue.tasks.isEmpty())
                check(runCatching { service.complete(user, id) }.exceptionOrNull() is IllegalStateException)
                check(store.get(user, id)!!.state == "FAILED")
            }
            "owner" -> {
                val id = upload(store, user, bytes)
                check(runCatching { service.complete("foreign", id) }.exceptionOrNull() is NoSuchElementException)
                check(store.get(user, id)!!.state == "UPLOADING" && queue.tasks.isEmpty())
            }
            else -> error("Unknown test mode")
        }
        println("Attachment admission $mode PASS")
    } finally { root.deleteRecursively() }
}
