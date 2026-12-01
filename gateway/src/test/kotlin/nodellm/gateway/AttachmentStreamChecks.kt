package nodellm.gateway

import java.io.File

/** Regression for F6: text sniffing streams through small chunks with boundary-safe UTF-8, and completion checks share one global gate. */
fun main() {
    val root = File(System.getProperty("java.io.tmpdir"), "attachment-stream-checks").apply { deleteRecursively(); mkdirs() }
    fun file(name: String, bytes: ByteArray) = root.resolve(name).apply { writeBytes(bytes) }

    val sample = "Perché è €𝄞 ok.\n".repeat(50).toByteArray()
    for (chunk in listOf(1, 2, 3, 4, 5, 7, 8192)) check(AttachmentSniffer.text(file("chunk-$chunk.txt", sample), chunk)) { "valid UTF-8 across $chunk-byte chunks" }
    check(!AttachmentSniffer.text(file("cut.txt", sample + byteArrayOf(0xE2.toByte(), 0x82.toByte())), 3)) { "truncated sequence at end of file" }
    check(!AttachmentSniffer.text(file("bad.txt", "ab".toByteArray() + byteArrayOf(0xC3.toByte()) + "cd".toByteArray()), 1)) { "malformed byte across chunks" }
    check(!AttachmentSniffer.text(file("nul.txt", "testo\u0000".toByteArray()), 2)) { "NUL" }
    check(!AttachmentSniffer.text(file("blank.txt", "   \n\t".toByteArray()), 4)) { "blank" }
    check(!AttachmentSniffer.text(file("ctrl.txt", ByteArray(100) { if (it % 2 == 0) 1 else 0x41 }), 8)) { "control characters" }
    check(AttachmentSniffer.text(file("big.txt", ByteArray(16 shl 20) { if (it % 80 == 79) 10 else 0x61 }))) { "16 MiB streamed" }
    check(!AttachmentSniffer.text(file("too-big.txt", ByteArray((16 shl 20) + 1) { 0x61 }))) { "over the text size limit" }

    val store = AttachmentStore(root.resolve("store"), AttachmentLimits(fileBytes = 4096, userBytes = 8192, chunkBytes = 64))
    fun upload(name: String, bytes: ByteArray): String {
        val meta = store.create("anna", name, bytes.size.toLong(), null)
        store.append("anna", meta.id, 0, bytes)
        return meta.id
    }
    val text = upload("verbale.txt", "Budget 1200 euro.".toByteArray())
    val binary = upload("binario.bin", byteArrayOf(0, 1, 2, 3))

    // With no permits, completion is refused after the timeout and the upload stays UPLOADING, so a retry is possible.
    val busy = Attachments(store, executor = { it.run() }, completionPermits = 0, busyTimeoutMillis = 10)
    val refusal = runCatching { busy.complete("anna", text) }.exceptionOrNull()
    check(refusal is IllegalStateException && "busy" in refusal.message.orEmpty()) { refusal.toString() }
    check(store.get("anna", text)!!.state == "UPLOADING") { "A busy completion must not change state" }

    // One permit: a failed completion releases it, so the next completion is not blocked.
    val gated = Attachments(store, executor = { it.run() }, completionPermits = 1, busyTimeoutMillis = 10)
    check(gated.complete("anna", binary).state == "FAILED") { "Unsupported binary must fail" }
    check(gated.complete("anna", text).state == "PREPARING" && store.get("anna", text)!!.state == "READY") { "Permit released after failure" }

    root.deleteRecursively()
    println("Attachment stream checks passed: chunk-boundary UTF-8, NUL, blank, control ratio, 16 MiB streamed, size limit, busy completion gate with permit release")
}
