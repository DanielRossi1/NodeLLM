package nodellm.android

import com.google.gson.JsonParser
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import nodellm.core.GgufByteSource
import nodellm.core.LocalModel
import nodellm.core.ModelRegistry
import nodellm.core.ModelDescriptor
import nodellm.core.ModelFileNames
import nodellm.core.SpeechMemory
import nodellm.core.SpeechModelHeader
import nodellm.gateway.ActiveSpeechModelRef
import nodellm.gateway.SpeechModelState
import nodellm.gateway.SpeechResidency
import nodellm.gateway.SpeechResidencyInputs
import nodellm.gateway.SpeechResidencyMode
import nodellm.gateway.SpeechResidencyPolicy

/**
 * Speech-to-text models in the library: whisper.cpp ggml header, kind and file names, the RAM estimate against the published
 * whisper.cpp memory table, and the Hugging Face listing of whisper files. Whisper dimensions per model are the published
 * model sizes (the same values whisper.cpp reads from the converted file); they are inputs to the estimate, not measurements.
 */
fun main() {
    headerAndKind()
    estimateBounds()
    catalogListing()
    verdictAndStatus()
    residentAndPlanning()
    legacyRegistryLoads()
    println("Speech model checks passed: ggml header and kind, file names, RAM estimate bounds, Hugging Face whisper listing, verdict, resident planning")
}

private fun ggml(vocabulary: Int = 51865, audioContext: Int = 1500, state: Int = 384, heads: Int = 6, layers: Int = 4,
                 textContext: Int = 448, textState: Int = state, textLayers: Int = 4, mels: Int = 80, ftype: Int = 1): ByteArray {
    val buffer = ByteBuffer.allocate(48 + 4096).order(ByteOrder.LITTLE_ENDIAN)
    buffer.putInt(SpeechModelHeader.MAGIC)
    listOf(vocabulary, audioContext, state, heads, layers, textContext, textState, heads, textLayers, mels, ftype).forEach { buffer.putInt(it) }
    return buffer.array()
}

private class BytesSource(private val bytes: ByteArray) : GgufByteSource {
    override val length: Long get() = bytes.size.toLong()
    override fun readAt(position: Long, target: ByteArray, offset: Int, count: Int): Int {
        if (position >= bytes.size) return -1
        val copied = minOf(count, bytes.size - position.toInt()); bytes.copyInto(target, offset, position.toInt(), position.toInt() + copied); return copied
    }
}

private fun rejects(message: String, block: () -> Unit) { check(runCatching(block).isFailure) { message } }

private fun headerAndKind() {
    val multilingual = SpeechModelHeader.parse(ggml())
    check(multilingual.multilingual && multilingual.vocabularySize == 51865 && multilingual.melBins == 80) { "tiny multilingual header is read" }
    check(multilingual.quantization == "F16") { "ftype 1 is F16, got ${multilingual.quantization}" }
    val english = SpeechModelHeader.parse(ggml(vocabulary = 51864))
    check(!english.multilingual) { "51864 tokens is an English-only model" }
    // Real small-model headers (ggml-small-q8_0.bin: 51865 tokens, 768 wide, 12+12 layers, ftype 2007) and a .en one (51864).
    val gson = com.google.gson.Gson()
    val smallQ8 = ggml(vocabulary = 51865, state = 768, heads = 12, layers = 12, textLayers = 12, ftype = 2007).copyOf(48)
    check(smallQ8.copyOfRange(4, 8).contentEquals(byteArrayOf(0x99.toByte(), 0xCA.toByte(), 0, 0)) && SpeechModelHeader.parse(smallQ8).multilingual) { "ggml-small-q8_0 header is multilingual" }
    val smallEn = ggml(vocabulary = 51864, state = 768, heads = 12, layers = 12, textLayers = 12, ftype = 2007).copyOf(48)
    check(!SpeechModelHeader.parse(smallEn).multilingual) { ".en header is English only" }
    // The page reads descriptor.speech.multilingual: it must be on the wire, and a v12 entry without it must still decode.
    val wire = com.google.gson.JsonParser.parseString(gson.toJson(SpeechModelHeader.parse(smallQ8))).asJsonObject
    check(wire.get("multilingual").asBoolean && wire.get("vocabularySize").asInt == 51865 && wire.get("quantization").asString == "Q8_0") { "multilingual is serialized: $wire" }
    check(!com.google.gson.JsonParser.parseString(gson.toJson(SpeechModelHeader.parse(smallEn))).asJsonObject.get("multilingual").asBoolean) { "English-only is serialized false" }
    val legacy = """{"vocabularySize":51865,"audioContext":1500,"audioState":768,"audioHeads":12,"audioLayers":12,"textContext":448,"textState":768,"textHeads":12,"textLayers":12,"melBins":80,"fileType":2007}"""
    check(gson.fromJson(legacy, SpeechModelHeader::class.java) == SpeechModelHeader.parse(smallQ8)) { "a registry entry stored before multilingual was exposed decodes unchanged" }
    check(SpeechModelHeader.parse(ggml(ftype = 2008)).quantization == "Q5_0") { "quantization version factor is removed from ftype 2008 (Q5_0)" }
    rejects("a GGUF file is not a ggml model") { SpeechModelHeader.parse("GGUF".toByteArray() + ByteArray(44)) }
    rejects("a truncated header is refused") { SpeechModelHeader.parse(ggml().copyOf(40)) }
    rejects("encoder and decoder widths must match") { SpeechModelHeader.parse(ggml(textState = 512)) }
    rejects("an unknown weight type is refused") { SpeechModelHeader.parse(ggml(ftype = 999)) }

    val root = File("build/speech-model-checks").apply { deleteRecursively(); mkdirs() }
    val file = File(root, "model-0b3f9d2e-7a4c-4f1e-9b8d-2c5e6f7a8b9c.bin").apply { writeBytes(ggml() + ByteArray(100_000)) }
    val descriptor = ModelDescriptor.describe(file, "ggml-tiny.bin")
    check(descriptor.isSpeechModel && descriptor.speech?.multilingual == true) { "a .bin speech file is a speech model" }
    check(descriptor.architecture == "whisper" && descriptor.declaredInputs == listOf("audio") && !descriptor.isImageModel && !descriptor.isProjector) {
        "speech descriptor is not a chat or image model"
    }
    check(descriptor.notLoadable?.contains("speech-to-text") == true) { "a speech model is refused as a chat model" }
    check(descriptor.bytes == file.length()) { "the descriptor carries the file size" }
    check(ModelDescriptor.describe(BytesSource(ggml(vocabulary = 51864)), "ggml-tiny.en.bin").speech?.multilingual == false) { "remote English-only header" }
    // Pre-download path: the descriptor of a range-read header is what the Info response serializes.
    val remote = com.google.gson.JsonParser.parseString(gson.toJson(ModelDescriptor.describe(BytesSource(smallQ8), "ggml-small-q8_0.bin"))).asJsonObject
    check(remote.getAsJsonObject("speech").get("multilingual").asBoolean) { "Info before download reports multilingual: $remote" }
    check(ModelDescriptor.describe(file, "ggml-tiny.bin").speech == java.io.RandomAccessFile(file, "r").use { SpeechModelHeader.read(nodellm.core.FileGgufSource(it)) }) { "the file and its header agree" }

    check(ModelFileNames.LIBRARY.matches("model-0b3f9d2e-7a4c-4f1e-9b8d-2c5e6f7a8b9c.bin")) { "library speech file name" }
    check(ModelFileNames.LIBRARY.matches("model-0b3f9d2e-7a4c-4f1e-9b8d-2c5e6f7a8b9c.gguf")) { "library GGUF file name" }
    check(!ModelFileNames.LIBRARY.matches("model-tiny.bin") && !ModelFileNames.LIBRARY.matches("ggml-tiny.bin")) { "only the node's own names are library files" }
    check(ModelFileNames.extensionFor("ggml-tiny.en-q5_1.bin") == "bin" && ModelFileNames.extensionFor("x/model.gguf") == "gguf") { "extension from the remote path" }
    check(ModelFileNames.extensionFor("notes.txt") == null) { "other files are not model files" }
    check(ModelFileNames.isWhisperName("ggml-large-v3-turbo-q8_0.bin") && ModelFileNames.isWhisperName("ggml-base.en.bin")) { "whisper names" }
    check(!ModelFileNames.isWhisperName("model.bin") && !ModelFileNames.isWhisperName("ggml-tiny.gguf")) { "other names are not whisper files" }
}

/** Published whisper.cpp memory table (README, "Memory usage"): disk size and total memory with the weights included. */
private fun estimateBounds() {
    val rows = listOf(
        Triple("tiny", Triple(384, 4, 6) to 4, Pair(75L shl 20, 273L * 1_000_000)),
        Triple("base", Triple(512, 6, 8) to 6, Pair(142L shl 20, 388L * 1_000_000)),
        Triple("small", Triple(768, 12, 12) to 12, Pair(466L shl 20, 852L * 1_000_000)),
        Triple("medium", Triple(1024, 24, 16) to 24, Pair(1536L shl 20, 2100L * 1_000_000)),
        Triple("large", Triple(1280, 32, 20) to 32, Pair(2969L shl 20, 3900L * 1_000_000)),
    )
    var previous = 0L
    for ((name, dims, sizes) in rows) {
        val (shape, textLayers) = dims
        val (state, layers, heads) = shape
        val header = SpeechModelHeader.parse(ggml(state = state, heads = heads, layers = layers, textLayers = textLayers))
        val estimate = SpeechMemory.estimate(header, sizes.first)
        val published = sizes.second
        val ratio = estimate.totalBytes.toDouble() / published
        check(ratio in 0.9..1.1) { "$name estimate ${estimate.totalBytes} is not within 10% of the published ${published}: ratio $ratio" }
        check(estimate.totalBytes > sizes.first && estimate.weightsBytes == sizes.first) { "$name: weights are the file size, the total is above it" }
        check(estimate.totalBytes > previous) { "$name: larger models need more RAM" }
        previous = estimate.totalBytes
    }
}

private const val MINIMAL_HASH = "0123456789abcdef0123456789abcdef01234567"
private fun sha(seed: Char) = seed.toString().repeat(64)

private fun catalogListing() {
    val http = object : HubHttp() {
        override fun json(path: String): ByteArray = when {
            path == "/api/models/ggerganov/whisper.cpp" || path == "/api/models/ggerganov/whisper.cpp/revision/$MINIMAL_HASH" ->
                """{"sha":"$MINIMAL_HASH","cardData":{"license":"mit"}}"""
            path == "/api/models/ggerganov/whisper.cpp/tree/$MINIMAL_HASH?recursive=true" -> """[
                {"type":"file","path":"ggml-tiny.en.bin","size":77704715,"lfs":{"oid":"${sha('a')}"}},
                {"type":"file","path":"ggml-base-q5_1.bin","size":59707625,"lfs":{"oid":"${sha('b')}"}},
                {"type":"file","path":"ggml-small.bin","size":487601967},
                {"type":"file","path":"ggml-small.en-q8_0.bin","size":1000,"lfs":{"oid":"${sha('d')}"}},
                {"type":"file","path":"README.md","size":1234},
                {"type":"file","path":"model-Q4.gguf","size":1000,"lfs":{"oid":"${sha('c')}"}}
            ]"""
            else -> error("unexpected Hub path $path")
        }.toByteArray()
    }
    val listing = HubCatalog(http).variants("ggerganov/whisper.cpp")
    @Suppress("UNCHECKED_CAST") val files = (listing["files"] as List<Map<String, Any?>>).associateBy { it["path"] }
    check(files.keys == setOf("ggml-tiny.en.bin", "ggml-base-q5_1.bin", "ggml-small.bin", "ggml-small.en-q8_0.bin", "model-Q4.gguf")) { "README is not a model file: ${files.keys}" }
    check(files["ggml-tiny.en.bin"]?.get("kind") == "stt" && files["ggml-tiny.en.bin"]?.get("supported") == true) { "whisper file with checksum is a supported stt variant" }
    check(files["ggml-tiny.en.bin"]?.get("multilingual") == false && files["ggml-base-q5_1.bin"]?.get("multilingual") == true) { "English-only is explicit in the listing" }
    check(files["ggml-small.en-q8_0.bin"]?.get("multilingual") == false && files["ggml-small.bin"]?.get("multilingual") == true) { "a .en infix before the quantization is English-only; ggml-small.bin is not" }
    check(files["ggml-small.bin"]?.get("supported") == false && files["ggml-small.bin"]?.get("reason").toString().contains("checksum")) { "no published checksum, not selectable" }
    check(files["model-Q4.gguf"]?.get("kind") == "gguf") { "GGUF files keep the gguf kind" }
    val variant = HubCatalog(http).resolve("ggerganov/whisper.cpp", MINIMAL_HASH, "ggml-tiny.en.bin")
    check(variant.kind == "stt" && variant.sha256 == sha('a') && variant.bytes == 77704715L) { "resolve keeps the pinned checksum and kind" }
    check(variant.url().endsWith("/resolve/$MINIMAL_HASH/ggml-tiny.en.bin")) { "pinned URL names the file" }
}

private fun verdictAndStatus() {
    val tiny = ModelDescriptor.speech(SpeechModelHeader.parse(ggml()), 78L shl 20)
    val roomy = SpeechModelMemory.assessment(tiny, 4L shl 30)
    check(roomy["basis"] == "ESTIMATE" && roomy["fit"] == "LIKELY_FITS") { "a roomy phone fits the tiny model as an estimate: $roomy" }
    val tight = SpeechModelMemory.assessment(tiny, 64L shl 20)
    check(tight["fit"] == "INSUFFICIENT") { "less free RAM than the estimate is insufficient: $tight" }
    val status = SpeechModelMemory.status(null, emptyList(), idleResidency, SpeechResidencyMode.AUTOMATIC, SpeechResidencyPolicy.decide(SpeechResidencyMode.AUTOMATIC, SpeechResidencyInputs(availableBytes = 4L shl 30, mainModelBytes = 0L, speechBytes = 300L shl 20, marginBytes = 512L shl 20)))
    check(status["activeId"] == null && status["installed"] == 0 && status["measured"] == false) { "no selection reports no resident model" }
}

private val idleResidency = SpeechResidency(SpeechModelState.ON_DEMAND, loaded = false, pins = 0, idleUnloadMillis = 300_000L)
private val loadedResidency = idleResidency.copy(state = SpeechModelState.LOADED, loaded = true)
private val pinnedResidency = idleResidency.copy(state = SpeechModelState.PINNED, pins = 1)

/**
 * The selected speech model counts as resident while its engine is loaded or pinned by a hands-free session, so its estimate
 * leaves the free RAM that main-model verdicts judge; unloaded and unpinned it is "loaded on demand" and reserves nothing.
 * Status and library JSON carry the same figures with the state, the basis and the measured flag the pages label.
 */
private fun residentAndPlanning() {
    val header = SpeechModelHeader.parse(ggml())
    val size = 78L shl 20
    val record = LocalModel("0b3f9d2e-7a4c-4f1e-9b8d-2c5e6f7a8b9c", "model-0b3f9d2e-7a4c-4f1e-9b8d-2c5e6f7a8b9c.bin", "Tiny", size, "0".repeat(64),
        ModelDescriptor.speech(header, size), 0L)
    val active = ActiveSpeechModelRef(record.id, "/models/${record.fileName}", record.displayName, true)
    val expected = SpeechMemory.estimate(header, size).totalBytes
    check(SpeechModelMemory.estimateBytes(active, listOf(record)) == expected) { "the selected model's estimate is the SpeechMemory total" }
    check(SpeechModelMemory.estimateBytes(null, listOf(record)) == null) { "no selection has no estimate" }
    check(SpeechModelMemory.estimateBytes(ActiveSpeechModelRef("gone", "/x", "Gone", true), listOf(record)) == null) { "a selection whose record is gone has no estimate" }

    // Per residency state: loaded and pinned reserve the estimate, on demand reserves nothing, no selection reserves nothing (null).
    check(SpeechModelMemory.reservedBytes(active, listOf(record), loadedResidency) == expected) { "loaded counts as resident" }
    check(SpeechModelMemory.reservedBytes(active, listOf(record), pinnedResidency) == expected) { "pinned reserves the peak for the next voice turn" }
    check(SpeechModelMemory.reservedBytes(active, listOf(record), idleResidency) == 0L) { "loaded on demand reserves nothing" }
    check(SpeechModelMemory.reservedBytes(null, listOf(record), loadedResidency) == null) { "no selection reserves nothing" }

    // The planners subtract only a model that is not resident yet: a loaded engine is already out of the measured free RAM (no double count),
    // pinned-not-loaded reserves its peak, on demand reserves nothing, no selection is null.
    check(SpeechModelMemory.planningReserveBytes(active, listOf(record), loadedResidency) == 0L) { "loaded is already out of free RAM: not reserved again" }
    check(SpeechModelMemory.planningReserveBytes(active, listOf(record), pinnedResidency) == expected) { "pinned and not loaded reserves the estimate" }
    check(SpeechModelMemory.planningReserveBytes(active, listOf(record), idleResidency) == 0L) { "on demand reserves nothing" }
    check(SpeechModelMemory.planningReserveBytes(null, listOf(record), pinnedResidency) == null) { "no selection: null" }
    check(SpeechModelMemory.planningFree(4L shl 30, SpeechModelMemory.planningReserveBytes(active, listOf(record), loadedResidency)) == 4L shl 30) { "a loaded speech model leaves the planning RAM unchanged" }

    // The residency verdict counts the speech model once: loaded, its RAM is already out of the free figure (speech bytes 0);
    // on demand or pinned-but-unloaded, the estimate must fit beside the free RAM and the margin.
    run {
        val margin = nodellm.core.RuntimeLimits.RUNTIME_MARGIN_BYTES
        val tight = expected + margin - 1
        val loaded = SpeechModelMemory.decision(SpeechResidencyMode.AUTOMATIC, active, listOf(record), tight, mainLoaded = true, mainWeightsBytes = null, speechLoaded = true)
        check(loaded.fits == true && loaded.marginLeftBytes == expected - 1) { "a loaded speech model is not counted twice: ${loaded.marginLeftBytes}" }
        val unloaded = SpeechModelMemory.decision(SpeechResidencyMode.AUTOMATIC, active, listOf(record), tight, mainLoaded = true, mainWeightsBytes = null, speechLoaded = false)
        check(unloaded.fits == false && unloaded.keepLoaded == false) { "an unloaded speech model is counted once beside the free RAM" }
    }

    val free = 4L shl 30
    check(SpeechModelMemory.planningFree(free, expected) == free - expected) { "the reserved bytes are subtracted from free RAM" }
    check(SpeechModelMemory.planningFree(free, 0L) == free) { "on demand leaves free RAM unchanged" }
    check(SpeechModelMemory.planningFree(free, null) == free) { "no selection leaves free RAM unchanged" }
    check(SpeechModelMemory.planningFree(64L shl 20, expected) == 0L) { "planning never goes negative" }
    // Arithmetic in the verdict's own terms: a chat model that fits the bare free RAM but not after the speech estimate is refused.
    check(SpeechModelMemory.planningFree(expected + 100L, expected) == 100L) { "headroom left after the speech model is exact" }

    val keys = setOf("activeId", "activeName", "multilingual", "state", "loaded", "pins", "idleUnloadSeconds", "residencyMode", "residencyDecision", "residentBytes", "estimateBytes",
        "basis", "measured", "installed")
    val status = SpeechModelMemory.status(active, listOf(record), idleResidency, SpeechResidencyMode.AUTOMATIC, SpeechResidencyPolicy.decide(SpeechResidencyMode.AUTOMATIC, SpeechResidencyInputs(availableBytes = 4L shl 30, mainModelBytes = 0L, speechBytes = 300L shl 20, marginBytes = 512L shl 20)))
    check(status.keys == keys) { "status keys: ${status.keys}" }
    check(status["activeId"] == record.id && status["activeName"] == "Tiny" && status["multilingual"] == true) { "status names the selected model: $status" }
    check(status["state"] == "on_demand" && status["loaded"] == false && status["residentBytes"] == 0L && status["estimateBytes"] == expected) {
        "on demand: counted as 0 now, estimate kept: $status"
    }
    check(status["idleUnloadSeconds"] == 300L && status["pins"] == 0 && status["basis"] == "ESTIMATE" && status["measured"] == false && status["installed"] == 1) {
        "status carries the idle policy and the estimate, not a measurement: $status"
    }
    val loaded = SpeechModelMemory.status(active, listOf(record), loadedResidency, SpeechResidencyMode.AUTOMATIC, SpeechResidencyPolicy.decide(SpeechResidencyMode.AUTOMATIC, SpeechResidencyInputs(availableBytes = 4L shl 30, mainModelBytes = 0L, speechBytes = 300L shl 20, marginBytes = 512L shl 20)))
    check(loaded["state"] == "loaded" && loaded["loaded"] == true && loaded["residentBytes"] == expected) { "loaded status counts the estimate: $loaded" }
    val pinned = SpeechModelMemory.status(active, listOf(record), pinnedResidency, SpeechResidencyMode.AUTOMATIC, SpeechResidencyPolicy.decide(SpeechResidencyMode.AUTOMATIC, SpeechResidencyInputs(availableBytes = 4L shl 30, mainModelBytes = 0L, speechBytes = 300L shl 20, marginBytes = 512L shl 20)))
    check(pinned["state"] == "pinned" && pinned["pins"] == 1 && pinned["residentBytes"] == expected) { "pinned status counts the estimate: $pinned" }
    val none = SpeechModelMemory.status(null, listOf(record), idleResidency, SpeechResidencyMode.AUTOMATIC, SpeechResidencyPolicy.decide(SpeechResidencyMode.AUTOMATIC, SpeechResidencyInputs(availableBytes = 4L shl 30, mainModelBytes = 0L, speechBytes = 300L shl 20, marginBytes = 512L shl 20)))
    check(none["activeId"] == null && none["residentBytes"] == null && none["estimateBytes"] == null && none["installed"] == 1) { "no selection: no component, library still counted: $none" }
}

/** Compatibility: a library written before the `speech` descriptor field (no key) still loads, with the field absent. */
private fun legacyRegistryLoads() {
    val dir = File("build/speech-legacy-registry").apply { deleteRecursively(); mkdirs() }
    val name = "model-0b3f9d2e-7a4c-4f1e-9b8d-2c5e6f7a8b9c.bin"
    File(dir, name).writeBytes(ggml() + ByteArray(1024))
    val registry = ModelRegistry(dir)
    val record = registry.register(File(dir, name), "Legacy record")
    val library = File(dir, "library.json")
    val models = JsonParser.parseString(library.readText()).asJsonArray
    models.forEach { it.asJsonObject.getAsJsonObject("descriptor").remove("speech") }
    library.writeText(models.toString())
    val reloaded = ModelRegistry(dir).list()
    check(reloaded.size == 1 && reloaded[0].id == record.id && reloaded[0].fileName == name) { "a library without the speech field still loads" }
    check(reloaded[0].descriptor.speech == null) { "an absent speech field reads as no speech header" }
}
