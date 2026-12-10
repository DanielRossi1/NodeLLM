package nodellm.gateway

import java.nio.file.Files

/** Attachment robustness: corrupt manifests, English diagnostics, bounded plain-text reads. */
fun main() {
    val root = Files.createTempDirectory("hunt-storage").toFile()
    try {
        val store = AttachmentStore(root.resolve("store"), AttachmentLimits(characters = 1_000))
        val service = Attachments(store, executor = { it.run() })
        val meta = store.create("a", "n.txt", 10, null)
        val message = runCatching { service.complete("a", meta.id) }.exceptionOrNull()?.message.orEmpty()
        check(message == "Incomplete upload: received 0 of 10 bytes.") { message }
        val manifest = root.resolve("store").walkTopDown().single { it.name == "meta.json" }
        manifest.writeText("{\"id\": \"broken")
        check(store.get("a", meta.id) == null && store.list("a").isEmpty()) { "a corrupt manifest reads as not found, like list()" }
        check(runCatching { service.complete("a", meta.id) }.exceptionOrNull() is NoSuchElementException)

        fun text(body: String) = root.resolve("t.txt").also { it.writeText(body) }
        check(BoundedText.read(text("\uFEFF  a\r\nb\rc \n\n"), 1_000) == "a\nb\nc")
        check(BoundedText.read(text("x".repeat(1_000)), 1_000)?.length == 1_000 && BoundedText.read(text("x".repeat(1_001)), 1_000) == null)
        check(BoundedText.read(text(" ".repeat(5_000) + "ok" + " ".repeat(5_000)), 1_000) == "ok") { "padding is trimmed, not counted" }
        check(BoundedText.read(text("a" + " ".repeat(2_000) + "b"), 1_000) == null)
        check(BoundedText.read(text("\r\n".repeat(400)), 1_000) == "")
        val huge = root.resolve("huge.txt")
        huge.outputStream().buffered().use { out -> val chunk = ByteArray(1 shl 20) { 'x'.code.toByte() }; repeat(64) { out.write(chunk) } }
        val before = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
        check(runCatching { DocumentText.extract(huge, "text/plain", 1_000) }.exceptionOrNull() is DocumentRejected)
        val grown = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } - before
        check(grown < 32L shl 20) { "an oversized file must not be materialized (heap grew $grown bytes)" }
    } finally { root.deleteRecursively() }
    println("Hunt storage checks passed: English upload message, corrupt manifest, bounded text reads")
}
