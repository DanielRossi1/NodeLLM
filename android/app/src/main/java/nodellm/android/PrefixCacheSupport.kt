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
    /** The registry SHA-256 of a library file, set by the runtime; null for a file outside the library (its tag then lacks the hash). */
    @Volatile var contentHash: (File) -> String? = { null }
    @Volatile private var tag: String? = null
    @Volatile private var written: String? = null

    /** What one warm-up produced: [prefixTokens] of the [promptTokens] are the stable prefix as planned by the native side (0 when none). */
    class Report(val prefixTokens: Int, val promptTokens: Int, val outcome: GenerationOutcome)

    /** Called after every load: the tag names the model in file names, so a replaced file never reuses old snapshots. */
    fun configure(handle: Long, file: File) {
        val name = tagOf(file)
        val path = directory?.also { it.mkdirs() }?.absolutePath.orEmpty()
        backend.nativeConfigurePrefixCache(handle, path.toByteArray(), name.toByteArray())
        tag = name; written = null
    }

    fun forget() { tag = null }

    /** Deletes the snapshots of [file]'s model when it leaves the library; the tag is read from the file, so call before it is removed. */
    fun removeFilesOf(file: File): Int {
        val path = directory?.absolutePath ?: return 0
        return backend.nativeRemovePrefixFiles(path.toByteArray(), tagOf(file).toByteArray())
    }

    private fun tagOf(file: File): String = PrefixCacheTag.ofModelFile(file.name, file.length(), file.lastModified(), runCatching { contentHash(file) }.getOrNull())

    /** Keeps the signature of a turn that really decoded its prompt, per kind of tool set; cancelled and cached turns keep the previous one. */
    fun record(parameters: GenerationParameters, outcome: GenerationOutcome) {
        val name = tag ?: return
        val timings = outcome.timings ?: return
        if (parameters.cacheOwner.isEmpty() || parameters.prefillOnly || outcome.reason == FinishReason.CANCELLED) return
        if (timings.prefillMs <= 0 || (outcome.promptTokens ?: 0) <= 0 || parameters.visualOutputFormat != VisualOutputFormat.NONE) return
        val target = signatureFile(name, PrefixSignature.kindOf(parameters.tools, parameters.builtinTools, parameters.externalServers)) ?: return
        // A short turn (a warm one) keeps the rate of the last trusted measure; only its prompt length is new.
        val previous = runCatching { PrefixSignature.decode(target.readText()).rate }.getOrNull()
        val rate = PrefixRate.measure(outcome.promptTokens!!, timings.reusedTokens, timings.prefillMs, previous)
        store(target, name, PrefixSignature.of(parameters, outcome.promptTokens!!, rate).encode())
    }

    /**
     * Stores the rate a warm-up measured in the saved signature of its kind, so the next warm-up after a load starts from it.
     * Without a saved signature nothing is stored: the next master turn writes one.
     */
    fun recordWarmUpRate(signature: PrefixSignature, rate: PrefixRate) {
        val name = tag ?: return
        val target = signatureFile(name, PrefixSignature.kindOf(signature.tools, signature.builtinTools, signature.externalServers)) ?: return
        val saved = runCatching { PrefixSignature.decode(target.readText()) }.getOrNull() ?: return
        if (saved.rate != rate) store(target, name, saved.copy(rate = rate).encode())
    }

    private fun store(target: File, name: String, text: String) {
        if (text == written) return
        val directory = target.parentFile ?: return
        val temporary = File(directory, "${target.name}.tmp")
        runCatching { AtomicWrite.write(target, text.toByteArray(), "Prefix signature not saved", temporary) }
            .onSuccess { written = text; PrefixSignatureFiles.prune(directory, name) }
            .onFailure { Log.w("NodeLLM", "Prefix signature not saved: ${it.message}") }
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
     * the warm-up prompt. No prefill rate is known yet; a streamed model then skips the warm-up.
     */
    fun synthesize(parameters: GenerationParameters): PrefixSignature? {
        val model = backend.models.firstOrNull()?.id ?: return null
        return PrefixSignature.of(parameters, backend.promptTokens(model, listOf(ChatMessage("user", WARM_UP_TEXT)), parameters).size)
    }

    /**
     * Prefills the saved prefix up to [until] tokens (0: the whole prefix) with the master's options, as a generation under the
     * same lock and owner as a real turn. The engine restores the longest saved chunk first and saves [until] when it is done.
     * [stop] is polled between small chunks. Returns null when no model is loaded.
     */
    fun warm(signature: PrefixSignature, until: Int, stop: () -> Boolean): Report? {
        val model = backend.models.firstOrNull()?.id ?: return null
        val parameters = signature.warmUpParameters(until)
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
