package nodellm.android

import java.io.File
import nodellm.core.*

/**
 * Regression for the Galaxy A52s audit (22 Nov): MiniCPM5 Q4_K_M, 1561318368 bytes, KV Q4_0, 1916092 kB MemAvailable,
 * 5.2 GB total. The resident budget (half of total RAM, see ResidentBudget) keeps it resident, as measured on the phone.
 * A 3 GB device has a resident budget equal to the measured free RAM, so the same model streams there.
 */
fun main(args: Array<String>) {
    val root = File(args.single()).also { check(it.mkdir()) }
    val phoneBytes = 1_561_318_368L
    val phoneAvailable = 1_916_092L * 1024
    val phoneTotal = 5_200_000_000L
    val phoneNumbers = mapOf("context_length" to 131072L, "block_count" to 42L, "attention.head_count" to 16L,
        "attention.head_count_kv" to 2L, "attention.key_length" to 128L, "attention.value_length" to 128L, "embedding_length" to 2048L)
    // MiniCPM5 layout for the streamed plan: 200 MiB fixed tensors and 42 blocks of 40 MiB (F32 sizes: 4 bytes per element).
    val phoneTensors = listOf(TensorSpan("token_embd.weight", 0, listOf(52_428_800L))) +
        (0 until 42).map { TensorSpan("blk.$it.attn_q.weight", 0, listOf(10_485_760L)) }
    data class Outcome(val error: String?, val notice: String?, val nativeLoads: Int, val loadedContext: Int?, val streamed: Boolean)
    fun attempt(name: String, available: Long, preset: ModelPreset, accept: Boolean, total: Long = phoneTotal): Outcome {
        val directory = File(root, name).also { check(it.mkdir()) }
        NodeRuntime(directory).use { node ->
            val files = node.modelStorage.registry.directory.also { check(it.mkdir()) }
            val file = File(files, "model-00000000-0000-4000-8000-000000000002.gguf")
            ContextGgufFixture.write(file, phoneNumbers, phoneBytes, phoneTensors)
            val record = node.modelStorage.registry.register(file, "MiniCPM5 phone fixture")
            node.context.manager.available = available
            node.context.manager.total = total
            node.backend.acceptLoads = accept
            node.modelStorage.savePreset(record.id, preset)
            val error = runCatching { node.modelStorage.load(record.id) }.exceptionOrNull()
            return Outcome(error?.message, node.modelStorage.loadNotice, node.backend.nativeLoads, node.backend.loadedContext, node.backend.loadedStreaming)
        }
    }
    val automatic = ModelPreset(contextSize = 2048, automatic = true, kvCache = KvCacheMode.Q4_0)
    val manual = ModelPreset(contextSize = 4096, automatic = false, kvCache = KvCacheMode.Q4_0)
    val results = listOf(
        // Resident budget covers the phone case: resident, no notice, and the context is planned for resident weights.
        "phone-resident" to attempt("phone-resident", phoneAvailable, automatic, accept = true),
        // The runtime refuses the planned resident load: the native message is kept and nothing is loaded.
        "phone-refused" to attempt("phone-refused", phoneAvailable, automatic, accept = false),
        // A 3 GB device: the resident need is above the measured free RAM, so the load streams with a notice.
        "tiny-streamed" to attempt("tiny-streamed", phoneAvailable + (200L shl 20), automatic, accept = true, total = 3_000_000_000L),
        // Not even streamed weights fit (600 MiB total keeps the resident budget at the measured 300 MiB).
        "no-ram" to attempt("no-ram", 300L shl 20, automatic, accept = true, total = 600L shl 20),
        // Plenty of RAM: resident, no notice, and the context is larger than the minimum.
        "roomy" to attempt("roomy", 4096L shl 20, automatic, accept = true, total = 16_000_000_000L),
        // A manual preset whose resident load cannot fit on the 3 GB device is streamed with a notice, never loaded resident.
        "manual-tight" to attempt("manual-tight", phoneAvailable + (400L shl 20), manual, accept = true, total = 3_000_000_000L),
    )
    val failures = mutableListOf<String>()
    fun expect(ok: Boolean, message: String) { if (!ok) failures += message }
    val resident = results[0].second
    expect(resident.error == null && resident.nativeLoads == 1 && resident.streamed == false && resident.notice == null && (resident.loadedContext ?: 0) >= 2048, "phone-resident: $resident")
    val refused = results[1].second
    expect(refused.error?.contains("Unexpected native load") == true && refused.nativeLoads == 1 && refused.loadedContext == null, "phone-refused: $refused")
    val tiny = results[2].second
    expect(tiny.error == null && tiny.nativeLoads == 1 && tiny.streamed == true && (tiny.loadedContext ?: 0) >= 2048, "tiny-streamed: $tiny")
    expect(tiny.notice?.contains("streamed from storage") == true, "tiny-streamed notice: ${tiny.notice}")
    val noRam = results[3].second
    expect(noRam.error?.contains("Not enough free RAM") == true && noRam.nativeLoads == 0, "no-ram: $noRam")
    val roomy = results[4].second
    expect(roomy.error == null && roomy.notice == null && roomy.streamed == false && (roomy.loadedContext ?: 0) > 2048, "roomy: $roomy")
    val manualCase = results[5].second
    expect(manualCase.error == null && manualCase.streamed == true && manualCase.loadedContext == 4096 && manualCase.notice != null, "manual-tight: $manualCase")
    val report = results.joinToString("\n") { (name, outcome) -> "$name: $outcome" }
    println(report)
    check(failures.isEmpty()) { "Automatic load regressions:\n${failures.joinToString("\n")}" }
    println("Automatic load checks passed: resident budget on the phone, streamed with notice on 3 GB, refused without RAM, manual presets planned")
}
