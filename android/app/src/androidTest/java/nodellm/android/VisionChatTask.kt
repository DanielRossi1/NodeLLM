package nodellm.android

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import nodellm.core.ChatMessage
import nodellm.core.FinishReason
import nodellm.core.GenerationParameters
import nodellm.gateway.AttachmentStore
import nodellm.gateway.Attachments
import nodellm.gateway.GenerationRequest
import java.io.File
import java.util.UUID
import java.util.concurrent.Executor

/**
 * Test task "visionchat" (model, projector, context, threads, imageTokens, textHash; fixtures PNG under files/smoke/vision/fx):
 * loads the pair in a separate backend and answers about images through the real node path: upload, preparer, READY,
 * Attachments.expand with IDs, ChatMessage.images, native mtmd generation. imageInput stays false in the public API; here
 * the preparer is built with a test-only check. No library, preset, conversation or key is touched.
 */
object VisionChatTask {
    private const val USER = "vision-chat-test"

    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val context = instrumentation.targetContext
        val node = (context.applicationContext as NodeApplication).node
        val report = linkedMapOf<String, Any?>("release" to BenchTask.releaseResidentEngine(instrumentation, node))
        val directory = File(context.filesDir, "smoke/vision").canonicalFile
        fun file(name: String) = File(directory, name).canonicalFile.also { require(it.parentFile == directory && it.isFile) { "$name must be a file under smoke/vision" } }
        val backend = NativeBackend()
        val root = File(context.cacheDir, "vision-chat-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            backend.load(file(arguments.getString("model") ?: error("Missing model")), "vision", (arguments.getString("context") ?: "4096").toInt(), (arguments.getString("threads") ?: "4").toInt())
            report["textBeforeAttach"] = VisionTextHash.run(backend, "projector not attached")
            val attach = backend.vision.attach(file(arguments.getString("projector") ?: error("Missing projector")), (arguments.getString("imageTokens") ?: "256").toInt())
            report["attach"] = mapOf("usable" to attach.usable, "error" to attach.error, "mrope" to attach.mrope, "initMs" to attach.initMs, "rssDeltaBytes" to attach.rssDeltaBytes)
            check(attach.usable) { "Projector not usable: ${attach.error}" }
            val chat = VisionChat(backend, Attachments(AttachmentStore(root), AndroidAttachmentPreparer(context) { if (backend.vision.ready) null else "no projector" }, executor = Executor { it.run() }), USER, File(directory, "fx"))
            report["memoryAttached"] = BenchEnv.memory()
            chat.scenarios(report)
            report["textAfterImages"] = VisionTextHash.run(backend, "after image turns")
            backend.vision.detach()
            report["textAfterDetach"] = VisionTextHash.run(backend, "projector detached")
            val hashes = listOf("textBeforeAttach", "textAfterImages", "textAfterDetach").map { (report[it] as Map<*, *>)["sha256"] }
            report["textHashesEqual"] = hashes.distinct().size == 1
            arguments.getString("textHash")?.let { expected -> check(hashes.all { it == expected }) { "Text-only hash differs from the baseline $expected: $hashes" } }
            check(hashes.distinct().size == 1) { "Text-only answers changed around the image turns: $hashes" }
            report["memoryEnd"] = BenchEnv.memory()
        } finally { backend.close(); root.deleteRecursively() }
        return report
    }
}

internal class VisionChat(private val backend: NativeBackend, internal val attachments: Attachments, private val user: String, private val fixtures: File) {
    internal fun upload(name: String): String {
        val bytes = File(fixtures, name).readBytes()
        val id = attachments.store.create(user, name, bytes.size.toLong(), null).id
        bytes.toList().chunked(attachments.store.limits.chunkBytes).fold(0L) { offset, chunk -> attachments.store.append(user, id, offset, chunk.toByteArray()); offset + chunk.size }
        attachments.complete(user, id)
        check(attachments.store.get(user, id)?.state == "READY") { "$name: ${attachments.store.get(user, id)}" }
        return id
    }

    /** One turn through the gateway expansion; [cancelAfter] fires the cancel that long after the start. */
    fun ask(prompt: String, images: List<String>, maxTokens: Int = 96, cancelAfter: Long? = null): Map<String, Any?> {
        val parameters = GenerationParameters(maxTokens, 0.0, 1.0, nodeClock = FixedClock.NOW)
        val request = attachments.expand(user, GenerationRequest(listOf(ChatMessage("user", prompt)), null, parameters, attachments = if (images.isEmpty()) emptyMap() else mapOf(0 to images)), 8000)
        val out = StringBuilder(); val start = SystemClock.elapsedRealtime(); var cancelledAt = 0L
        val outcome = backend.generate("vision", request.messages, parameters, { (cancelAfter != null && SystemClock.elapsedRealtime() - start >= cancelAfter).also { if (it && cancelledAt == 0L) cancelledAt = SystemClock.elapsedRealtime() - start } }) { out.append(it) }
        val wall = SystemClock.elapsedRealtime() - start; val timings = outcome.timings
        return linkedMapOf("prompt" to prompt, "images" to images.size, "answer" to out.toString(), "reason" to outcome.reason.name, "promptTokens" to outcome.promptTokens,
            "completionTokens" to outcome.completionTokens, "wallMs" to wall, "prefillMs" to timings?.prefillMs, "decodeMs" to timings?.decodeMs,
            "decodeTokensPerSecond" to timings?.let { t -> outcome.completionTokens?.takeIf { it > 1 && t.decodeMs > 0 }?.let { it * 1000.0 / t.decodeMs } },
            "cancelledAfterMs" to cancelledAt.takeIf { it > 0 }, "log" to backend.nativeLogLines().filter { it.contains("image prefill") || it.contains("image answer") }.takeLast(2), "vmHwmKb" to BenchEnv.memory()["vmHwmKb"])
    }

    fun scenarios(report: MutableMap<String, Any?>) {
        val scene = upload("scene.png"); val shapes = upload("shapes.png"); val text = upload("text.png")
        report["describe"] = ask("Describe this image in one or two sentences.", listOf(scene))
        report["count"] = ask("How many circles and how many squares are in the image? Answer briefly.", listOf(shapes))
        report["ocr"] = ask("Read the text in the image exactly.", listOf(text), 32)
        report["noImage"] = ask("Describe this image in one or two sentences.", emptyList())
        report["pair"] = ask("Image 1 is first and image 2 is second. Name the shape and color in each.", listOf(upload("pair-1.png"), upload("pair-2.png")))
        // 1 s lands in the system prompt decode before the image chunk; 9 s lands inside the encode (it starts near 6.5 s and takes 6 to 13 s).
        for ((name, after) in listOf("cancelBeforeImage" to 1000L, "cancelEncode" to 9000L)) {
            report[name] = ask("How many circles are in the image?", listOf(shapes), cancelAfter = after)
            check((report[name] as Map<*, *>)["reason"] == FinishReason.CANCELLED.name) { "$name was not reported as CANCELLED" }
        }
        report["afterCancel"] = ask("How many squares are in the image? Answer briefly.", listOf(shapes))
        report["repeatDescribe"] = ask("Describe this image in one or two sentences.", listOf(scene))
    }
}
