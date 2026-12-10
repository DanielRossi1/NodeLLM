package nodellm.android

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import nodellm.core.ChatMessage
import nodellm.core.GenerationParameters
import nodellm.gateway.AttachmentStore
import nodellm.gateway.Attachments
import nodellm.gateway.GenerationRequest
import java.io.File
import java.util.UUID
import java.util.concurrent.Executor

/**
 * Test task "visionreuse" (model, projector = file names under files/models, context, threads; fixtures PNG under files/smoke/vision/fx):
 * runs scripted image conversations (VisionReuseFlows) three times through the real node path: full re-prefill (nothing kept),
 * embedding cache, embedding cache plus KV reuse. Greedy answers must be identical; per-step timings and VmHWM are reported.
 * The library files are only read. No library, preset, conversation or key is touched.
 */
object VisionReuseTask {
    /** "default" leaves the settings an attach gives (cache on, KV reuse on): what the app runs with. */
    private val configs = listOf("full" to (0L to false), "embeddings" to (32L shl 20 to false), "embeddingsKv" to (32L shl 20 to true), "default" to null)

    fun run(instrumentation: Instrumentation, arguments: Bundle): Map<String, Any?> {
        val context = instrumentation.targetContext
        val node = (context.applicationContext as NodeApplication).node
        val report = linkedMapOf<String, Any?>("release" to BenchTask.releaseResidentEngine(instrumentation, node))
        val models = File(context.filesDir, "models").canonicalFile
        fun library(name: String) = File(models, name).canonicalFile.also { require(it.parentFile == models && it.isFile) { "$name must be a file under files/models" } }
        val fixtures = File(context.filesDir, "smoke/vision/fx").canonicalFile
        val backend = NativeBackend()
        val root = File(context.cacheDir, "vision-reuse-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            backend.load(library(arguments.getString("model") ?: error("Missing model")), "vision", (arguments.getString("context") ?: "6144").toInt(), (arguments.getString("threads") ?: "4").toInt())
            val hashBefore = VisionTextHash.run(backend, "projector not attached")["sha256"]
            val projector = library(arguments.getString("projector") ?: error("Missing projector"))
            val attach = backend.vision.attach(projector)
            check(attach.usable) { "Projector not usable: ${attach.error}" }
            val chat = VisionChat(backend, Attachments(AttachmentStore(root), AndroidAttachmentPreparer(context) { null }, executor = Executor { it.run() }), "vision-reuse-test", fixtures)
            val ids = HashMap<String, String>()
            val only = arguments.getString("flows")?.split(',')
            val results = VisionReuseFlows.all.filter { only == null || it.name in only }.associate { it.name to LinkedHashMap<String, List<Map<String, Any?>>>() }
            val wanted = arguments.getString("configs")?.split(',')
            for ((config, setting) in configs.filter { wanted == null || it.first in wanted || it.first == "full" }) {
                if (setting != null) check(backend.vision.configureReuse(setting.first, setting.second)) { "configureReuse failed" }
                else check(backend.vision.attach(projector).usable) { "re-attach failed" }  // a fresh attach: the settings the app runs with
                for (flow in VisionReuseFlows.all.filter { only == null || it.name in only }) results.getValue(flow.name)[config] = play(backend, chat, ids, flow, results.getValue(flow.name)["full"])
                report["memoryAfter_$config"] = BenchEnv.memory()
            }
            val differences = results.flatMap { (flow, byConfig) -> byConfig.flatMap { (config, steps) -> steps.mapIndexedNotNull { index, step ->
                val base = byConfig.getValue("full")[index]["answer"]; if (step["answer"] == base) null else "$flow/$config/step${index + 1}" } } }
            report["flows"] = results; report["differences"] = differences; report["identical"] = differences.isEmpty()
            check(backend.vision.configureReuse(32L shl 20, false))
            val hashAfter = VisionTextHash.run(backend, "after image turns")["sha256"]
            report["textHashBefore"] = hashBefore; report["textHashAfter"] = hashAfter; report["textHashesEqual"] = hashBefore == hashAfter
            arguments.getString("textHash")?.let { check(hashBefore == it && hashAfter == it) { "Text-only hash differs from $it" } }
            backend.vision.detach()
        } finally { backend.close(); root.deleteRecursively() }
        return report
    }

    /** Plays one flow in order; the answers of [baseline] (the full pass) feed the later steps, so every pass sees the same prompts. */
    private fun play(backend: NativeBackend, chat: VisionChat, ids: MutableMap<String, String>, flow: ReuseFlow, baseline: List<Map<String, Any?>>?): List<Map<String, Any?>> {
        val answers = ArrayList<String>(); val steps = ArrayList<Map<String, Any?>>()
        for ((index, build) in flow.steps.withIndex()) {
            val messages = build(baseline?.map { it["answer"] as String } ?: answers)
            val attachments = messages.withIndex().filter { it.value.images.isNotEmpty() }.associate { (at, message) -> at to message.images.map { ids.getOrPut(it) { chat.upload(it) } } }
            val parameters = GenerationParameters(64, 0.0, 1.0, nodeClock = FixedClock.NOW, cacheOwner = "vision-reuse-owner")
            val request = chat.attachments.expand("vision-reuse-test", GenerationRequest(messages.map { m -> ChatMessage(m.role, m.text, toolCallId = m.tool, name = m.tool) }, null, parameters, attachments = attachments), 8000)
            val out = StringBuilder(); val start = SystemClock.elapsedRealtime()
            val outcome = backend.generate("vision", request.messages, parameters, { false }) { out.append(it) }
            val timings = outcome.timings
            answers += out.toString()
            steps += linkedMapOf("step" to index + 1, "answer" to out.toString(), "reason" to outcome.reason.name, "promptTokens" to outcome.promptTokens, "completionTokens" to outcome.completionTokens,
                "wallMs" to SystemClock.elapsedRealtime() - start, "prefillMs" to timings?.prefillMs, "decodeMs" to timings?.decodeMs,
                "log" to backend.nativeLogLines().filter { it.contains("image prefill") }.takeLast(1), "vmHwmKb" to BenchEnv.memory()["vmHwmKb"])
        }
        return steps
    }
}
