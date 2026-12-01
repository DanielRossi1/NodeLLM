package nodellm.android

import android.util.Log
import nodellm.core.*
import java.io.File

/**
 * Kotlin side of the prefix cache (native/prefix-snapshot-*.cpp): names the loaded model's files, keeps the signature of
 * the master's last prefill beside them, and replays it as a warm-up. Files live under the app's prompt-cache directory.
 */
internal class PrefixCacheSupport(private val backend: NativeBackend) {
    /** Set once by the runtime; null keeps snapshots in RAM only. */
    @Volatile var directory: File? = null
    @Volatile private var tag: String? = null
    @Volatile private var written: String? = null

    /** What one warm-up produced: [prefixTokens] of the [promptTokens] are the stable prefix as planned by the native side (0 when none). */
    class Report(val prefixTokens: Int, val promptTokens: Int, val outcome: GenerationOutcome)

    /** Called after every load: the tag names the model in file names, so a replaced file never reuses old snapshots. */
    fun configure(handle: Long, file: File) {
        val name = PrefixCacheTag.of(file.name, file.length().toString(), file.lastModified().toString())
        val path = directory?.also { it.mkdirs() }?.absolutePath.orEmpty()
        backend.nativeConfigurePrefixCache(handle, path.toByteArray(), name.toByteArray())
        tag = name; written = null
    }

    fun forget() { tag = null }

    /** Keeps the signature of a turn that really decoded its prompt, per kind of tool set; cancelled and cached turns keep the previous one. */
    fun record(parameters: GenerationParameters, outcome: GenerationOutcome) {
        val name = tag ?: return
        val timings = outcome.timings ?: return
        if (parameters.cacheOwner.isEmpty() || parameters.prefillOnly || outcome.reason == FinishReason.CANCELLED) return
        if (timings.prefillMs <= 0 || (outcome.promptTokens ?: 0) <= 0 || parameters.visualOutputFormat != VisualOutputFormat.NONE) return
        val text = PrefixSignature.of(parameters, outcome.promptTokens!!, timings.prefillMs).encode()
        if (text == written) return
        val target = signatureFile(name, PrefixSignature.kindOf(parameters.tools)) ?: return
        val directory = target.parentFile ?: return
        val temporary = File(directory, "${target.name}.tmp")
        runCatching { temporary.writeText(text); check(temporary.renameTo(target) || (target.delete() && temporary.renameTo(target))) }
            .onSuccess { written = text; PrefixSignatureFiles.prune(directory, name) }
            .onFailure { Log.w("NodeLLM", "Prefix signature not saved: ${it.message}"); temporary.delete() }
    }

    /**
     * The saved plain chat signature of this model, if any. Work kinds are never returned: they would prefill a prefix that
     * no chat turn renders. A damaged file is logged and ignored.
     */
    fun savedSignature(): PrefixSignature? {
        val name = tag ?: return null
        val folder = directory ?: return null
        val file = PrefixSignatureFiles.chatFile(folder, name) ?: return null
        return runCatching { PrefixSignature.decode(file.readText()) }
            .onFailure { Log.w("NodeLLM", "Prefix signature ignored: ${it.message}") }.getOrNull()
    }

    /** The saved Work signatures of this model, newest first (see [PrefixSignatureFiles.workSignatures]). */
    fun savedWorkSignatures(): List<PrefixSignature> {
        val name = tag ?: return emptyList()
        return directory?.let { PrefixSignatureFiles.workSignatures(it, name) }.orEmpty()
    }

    /**
     * A signature for a model that has no saved master turn yet: the master's current settings, with the token count of
     * the warm-up prompt. Prefill time is unknown, so it is 0; a streamed model then skips the warm-up.
     */
    fun synthesize(parameters: GenerationParameters): PrefixSignature? {
        val model = backend.models.firstOrNull()?.id ?: return null
        return PrefixSignature.of(parameters, backend.promptTokens(model, listOf(ChatMessage("user", WARM_UP_TEXT)), parameters).size, 0)
    }

    /**
     * Prefills the saved prefix with the master's options, as a generation under the same lock and owner as a real turn.
     * [stop] is polled between small chunks. Returns null when no model is loaded.
     */
    fun warm(signature: PrefixSignature, stop: () -> Boolean): Report? {
        val model = backend.models.firstOrNull()?.id ?: return null
        val parameters = signature.warmUpParameters()
        val message = listOf(ChatMessage("user", WARM_UP_TEXT))
        // The boundary is computed natively (prefix-boundary.hpp): templates that reject a lone system message have no
        // system-only render, so counting it here would report 0 for a prefix that is in fact saved.
        val promptTokens = backend.promptTokens(model, message, parameters).size
        val outcome = backend.generateWarmUp(model, message, parameters, stop)
        return Report(outcome.timings?.prefixBoundary ?: 0, promptTokens, outcome)
    }

    /** Native counters of the loaded model's snapshots, for the engine memory view. */
    fun stats(): Map<String, Any?> = runCatching { backend.nativePrefixStats(backend.handle)?.let { values ->
        mapOf("prefixBytes" to values[0], "prefixEntries" to values[1], "prefixMemoryHits" to values[2],
            "prefixDiskHits" to values[3], "prefixMisses" to values[4], "prefixDiskSaves" to values[5]) } }.getOrNull().orEmpty()

    private fun signatureFile(name: String, kind: String): File? = directory?.let { PrefixSignatureFiles.file(it, name, kind) }

    private companion object { const val WARM_UP_TEXT = "Warm-up." }
}
