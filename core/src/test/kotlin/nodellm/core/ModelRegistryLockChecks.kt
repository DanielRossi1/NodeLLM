package nodellm.core

import com.google.gson.Gson
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Regression (24 Nov, phone "Long monitor contention" at ModelRegistry.list): a listing that re-reads a stale GGUF header
 *  held the registry monitor, so every other registry call waited for the header read and the library save. */
fun main() {
    val root = Files.createTempDirectory("registry-lock-checks").toFile()
    val pool = Executors.newFixedThreadPool(2)
    try {
        val name = "model-${UUID.randomUUID()}.gguf"
        val weights = ScalarGgufFixture.write(File(root, name), ScalarGgufFixture.olmoeHeader)
        val stale = LocalModel(UUID.randomUUID().toString(), name, "OLMoE", weights.length(), "0".repeat(64),
            ModelDescriptor("olmoe", "OLMoE 1B 7B 0924 Instruct", "Q4_0", listOf("text"), 4096, weights.length(), layers = 16), 0)
        val library = File(root, "library.json")
        library.writeText(Gson().toJson(listOf(stale)))
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val registry = ModelRegistry(root, inspect = { file -> entered.countDown(); release.await(10, TimeUnit.SECONDS); ModelDescriptor.inspect(file) })

        val listing = pool.submit<List<LocalModel>> { registry.list() }
        check(entered.await(10, TimeUnit.SECONDS)) { "the listing never re-read the stale weights" }
        // The listing is parked inside the header read. Unrelated registry calls must still complete.
        val unregistered = pool.submit<List<File>> { registry.unregistered() }
        check(unregistered.get(2, TimeUnit.SECONDS).isEmpty()) { "unregistered() returned unexpected weights" }
        check(!listing.isDone) { "the listing finished before its header read was released" }
        release.countDown()
        val refreshed = listing.get(10, TimeUnit.SECONDS).single()
        check(refreshed.descriptorVersion == ModelRegistry.DESCRIPTOR_VERSION) { "stale record not refreshed: $refreshed" }
        check(library.readText().contains("\"descriptorVersion\":${ModelRegistry.DESCRIPTOR_VERSION}")) { "refresh not saved" }
        // The cache follows the stored file: a record written by another writer is seen by the next listing.
        val second = LocalModel(UUID.randomUUID().toString(), "model-${UUID.randomUUID()}.gguf", "Second", 1, "0".repeat(64),
            refreshed.descriptor, 0, descriptorVersion = ModelRegistry.DESCRIPTOR_VERSION)
        library.writeText(Gson().toJson(listOf(refreshed, second)))
        check(registry.list().size == 1 && registry.list().single().id == refreshed.id) { "external library change not reflected" }
        println("Model registry lock checks passed: a listing reading weights holds no registry lock; the saved refresh and cache invalidation hold")
    } finally { pool.shutdownNow(); root.deleteRecursively() }
}
