package nodellm.gateway

import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val SLOW_SYNC_MILLIS = 800L

/** Reads do not wait for fsync, quota holds under concurrent uploads, abandoned PREPARING records expire, users stay isolated. */
fun main() {
    val root = File(System.getProperty("java.io.tmpdir"), "attachment-concurrency-checks").apply { deleteRecursively(); mkdirs() }
    val failures = listOf(
        "PREPARING expiry" to { preparingRecordsExpire(root) },
        "declared-bytes reservation" to { declaredUploadsReserveQuota(root) },
        "parallel uploads" to { parallelUploadsKeepBytesAndQuota(root) },
        "reads during fsync" to { readsDoNotWaitForSync(root) },
        "append timing" to { appendTiming(root) },
        "isolation" to { isolationHolds(root) },
        "same-millisecond order" to { sameMillisecondOrder(root) },
    ).mapNotNull { (name, body) -> runCatching(body).exceptionOrNull()?.let { "$name: ${it.message ?: it}" } }
    root.deleteRecursively()
    check(failures.isEmpty()) { "Attachment concurrency checks failed:\n" + failures.joinToString("\n") }
    println("Attachment concurrency checks passed: PREPARING expiry, declared-bytes reservation, parallel uploads, reads during fsync, isolation")
}

private fun preparingRecordsExpire(root: File) {
    var now = 0L
    val store = AttachmentStore(File(root, "preparing"), AttachmentLimits(fileBytes = 10, userBytes = 100, userFiles = 1, uploadMillis = 1_000), ticks = { now })
    val stuck = store.create("owner", "a.txt", 5, null)
    store.update("owner", stuck.id) { it.copy(state = "PREPARING") }
    now = 500
    check(runCatching { store.create("owner", "b.txt", 5, null) }.exceptionOrNull() is AttachmentQuota) { "a fresh PREPARING record keeps its quota" }
    now = 1_500
    val next = store.create("owner", "b.txt", 5, null)
    check(store.get("owner", stuck.id) == null && store.get("owner", next.id)?.state == "UPLOADING") { "a PREPARING record older than the timeout is reclaimed" }
}

/** Declared bytes of an upload count against the user quota before any byte arrives; the reservation is not counted twice. */
private fun declaredUploadsReserveQuota(root: File) {
    val store = AttachmentStore(File(root, "reserve"), AttachmentLimits(fileBytes = 4096, userBytes = 10_000, userFiles = 10, chunkBytes = 4000))
    val first = store.create("owner", "a.bin", 4000, null)
    val second = store.create("owner", "b.bin", 4000, null)
    check(runCatching { store.create("owner", "c.bin", 4000, null) }.exceptionOrNull() is AttachmentQuota) { "two uploads of 4000 bytes reserve the quota" }
    store.append("owner", first.id, 0, ByteArray(4000))
    store.append("owner", second.id, 0, ByteArray(4000))
    check(runCatching { store.create("owner", "c.bin", 4000, null) }.exceptionOrNull() is AttachmentQuota) { "written bytes keep the quota" }
}

/** 16 racing creates admit exactly userFiles; 4 parallel uploads to different attachments lose no byte. */
private fun parallelUploadsKeepBytesAndQuota(root: File) {
    val store = AttachmentStore(File(root, "parallel"), AttachmentLimits(fileBytes = 64, userBytes = 100_000, userFiles = 4, chunkBytes = 16))
    val pool = Executors.newFixedThreadPool(16)
    try {
        val created = (1..16).map { i -> pool.submit(Callable { runCatching { store.create("owner", "f$i.bin", 64, null) }.getOrNull() }) }
            .mapNotNull { it.get() }
        check(created.size == 4) { "exactly userFiles creates succeed under contention: ${created.size}" }
        val payloads = created.associate { it.id to ByteArray(64) { index -> (index * 7 + it.hashCode()).toByte() } }
        created.map { meta -> pool.submit(Callable {
            for (offset in 0 until 64 step 16) store.append("owner", meta.id, offset.toLong(), payloads.getValue(meta.id).copyOfRange(offset, offset + 16))
        }) }.forEach { it.get() }
        for (meta in created) {
            check(store.get("owner", meta.id)?.received == 64L) { "received bytes recorded for ${meta.id}" }
            check(store.original("owner", meta.id).readBytes().contentEquals(payloads.getValue(meta.id))) { "no byte lost or misplaced for ${meta.id}" }
        }
        check(runCatching { store.create("owner", "x.bin", 1, null) }.exceptionOrNull() is AttachmentQuota) { "file limit still holds after uploads" }
    } finally { pool.shutdown() }
}

/** A read issued while a manifest fsync is blocked returns at once: it sees the last durable manifest, not the pending one. */
private fun readsDoNotWaitForSync(root: File) {
    val armed = AtomicBoolean(false)
    val syncing = CountDownLatch(1)
    val store = AttachmentStore(File(root, "slow"), AttachmentLimits(fileBytes = 1024, userBytes = 100_000, userFiles = 4, chunkBytes = 64),
        stage = { step -> if (step == "sync" && armed.compareAndSet(true, false)) { syncing.countDown(); Thread.sleep(SLOW_SYNC_MILLIS) } })
    val meta = store.create("owner", "slow.txt", 128, null)
    armed.set(true)
    val appender = Thread { store.append("owner", meta.id, 0, ByteArray(64)) }
    appender.start()
    check(syncing.await(5, TimeUnit.SECONDS)) { "the slow fsync was reached" }
    val started = System.nanoTime()
    val read = store.get("owner", meta.id)
    val readMillis = (System.nanoTime() - started) / 1_000_000
    check(read?.received == 0L && readMillis < SLOW_SYNC_MILLIS / 2) { "get waited $readMillis ms behind a $SLOW_SYNC_MILLIS ms fsync" }
    appender.join()
    check(store.get("owner", meta.id)?.received == 64L) { "the append completes after the fsync" }
    println("Attachment get during a $SLOW_SYNC_MILLIS ms injected manifest fsync: $readMillis ms")
}

/** Host timing of append with real fsync, with the user's folder full (64 records): median and max of 32 chunks of 64 KiB. Reported only. */
private fun appendTiming(root: File) {
    val chunk = 64 shl 10
    val store = AttachmentStore(File(root, "timing"), AttachmentLimits(fileBytes = 32L * chunk, userBytes = 64L shl 20, userFiles = 64, chunkBytes = chunk))
    repeat(63) { store.create("owner", "other$it.bin", 1, null) }
    val meta = store.create("owner", "timing.bin", 32L * chunk, null)
    val data = ByteArray(chunk) { it.toByte() }
    val millis = (0 until 32).map { index ->
        val started = System.nanoTime()
        store.append("owner", meta.id, index.toLong() * chunk, data)
        (System.nanoTime() - started) / 1e6
    }.sorted()
    println("Attachment append (64 KiB chunk, 64 records, host fsync): median ${"%.2f".format(millis[millis.size / 2])} ms, max ${"%.2f".format(millis.last())} ms")
}

private fun isolationHolds(root: File) {
    val store = AttachmentStore(File(root, "isolation"), AttachmentLimits(fileBytes = 1024, userBytes = 100_000, userFiles = 8, chunkBytes = 1024))
    val anna = store.create("anna", "a.txt", 8, null)
    repeat(3) { store.create("bruno", "b$it.txt", 8, null) }
    check(store.get("bruno", anna.id) == null && store.list("anna").map { it.id } == listOf(anna.id)) { "reads are scoped to the owner" }
    check(!store.delete("bruno", anna.id) && store.get("anna", anna.id) != null) { "delete is scoped to the owner" }
    check(runCatching { store.append("bruno", anna.id, 0, ByteArray(8)) }.exceptionOrNull() is NoSuchElementException) { "append is scoped to the owner" }
    store.purge("bruno")
    check(store.list("bruno").isEmpty() && store.get("anna", anna.id)?.state == "UPLOADING") { "purge is scoped to the owner" }
}

/** Attachments created in the same millisecond list in a fixed order (ties by id), whatever the directory order. */
private fun sameMillisecondOrder(root: File) {
    val store = AttachmentStore(File(root, "ties"), ticks = { 0L }, clock = { 7L })
    val ids = List(5) { store.create("owner", "f$it.txt", 3, null).id }
    val listed = store.list("owner").map { it.id }
    check(listed == ids.sorted()) { "ties must sort by id: $listed" }
}
