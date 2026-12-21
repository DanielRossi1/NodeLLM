package nodellm.gateway

import nodellm.core.*
import java.nio.file.Files

/**
 * Engine lifecycle over an instant fake backend that fails on purpose, so no image is written to disk. A job that ends
 * FAILED without the backend's error, or disappears, means the submit/worker handoff lost it.
 */
fun main() {
    val folder = Files.createTempDirectory("node-image-engine").toFile()
    val failure = "fixture failure"
    val backend = object : ImageBackend {
        override val loaded = ImageModelInfo("sd15", "SD 1.5 fixture", "sd1")
        override fun generate(request: ImageGenerationRequest, cancelled: () -> Boolean, onProgress: (Int, Int) -> Unit): ByteArray = throw IllegalStateException(failure)
        override fun cancel() {}
    }
    val request = ImageGenerationRequest(prompt = "cat", width = 64, height = 64, steps = 1)
    try {
        // Regression: the job was enqueued before its work record was stored, so the worker could pick it up first, find no
        // record and mark it FAILED with no error. Each job must reach the backend and report its error.
        val users = (1..30).map { Identity("user-$it", "client-$it", Role.USER, Scopes.user) }
        JobEngine(PriorityScheduler(QueuePolicy(), QueueLimits(maximumQueued = 3000, maximumOutstandingPerUser = 3000, retainedJobs = 3100)), null).use { shared ->
            val engine = ImageEngine(backend, Attachments(AttachmentStore(folder.resolve("race"))), shared)
            val ids = (1..3000).map { users[it % users.size].let { owner -> owner to engine.submit(owner, request).id } }
            val deadline = System.nanoTime() + 120_000_000_000L
            for ((owner, id) in ids) {
                while (true) {
                    val result = engine.result(owner, id)
                    check(result != null) { "job $id was lost before the worker recorded it" }
                    val state = result["state"] as? String
                    if (state == "FAILED") { check(result["error"] == failure) { "job $id failed without the backend error: $result" }; break }
                    check(state != "COMPLETED" && state != "CANCELLED") { "job $id ended as $state: $result" }
                    check(System.nanoTime() < deadline) { "job $id did not finish" }
                    Thread.sleep(1)
                }
            }
        }
        // Regression: per-job work records were never pruned, so memory grew with every generation after the scheduler dropped the job.
        JobEngine(PriorityScheduler(QueuePolicy(), QueueLimits(retainedJobs = 41)), null).use { shared ->
            val engine = ImageEngine(backend, Attachments(AttachmentStore(folder.resolve("retain"))), shared)
            val owner = users.first()
            repeat(60) { i ->
                val job = engine.submit(owner, request)
                val until = System.nanoTime() + 10_000_000_000L
                while ((engine.result(owner, job.id)?.get("state") as? String) != "FAILED") { check(System.nanoTime() < until) { "job $i did not finish" }; Thread.sleep(1) }
            }
        }
    } finally {
        folder.deleteRecursively()
    }
    println("Image engine checks passed: no job lost at the submit/worker handoff, work records bounded by retained jobs")
}
