@file:Suppress("UNUSED_PARAMETER")
package nodellm.android

import java.io.File
import nodellm.core.*
import nodellm.gateway.JobEngine
import nodellm.gateway.NodeActivity

class FixturePreferences {
    val values = mutableMapOf<String, Any>()
    /** Commits that write the remembered-model key are refused this many times, like a failing disk. */
    var refusedRememberedWrites = 0
    fun getString(key: String, fallback: String?): String? = values[key] as? String ?: fallback
    fun getLong(key: String, fallback: Long): Long = values[key] as? Long ?: fallback
    fun getInt(key: String, fallback: Int): Int = values[key] as? Int ?: fallback
    fun contains(key: String): Boolean = values.containsKey(key)
    fun edit() = Editor()
    /** Changes apply at commit, as SharedPreferences does, so a refused commit leaves the values untouched. */
    inner class Editor {
        private val changes = mutableListOf<Pair<String, Any?>>()
        fun putString(key: String, value: String): Editor { changes += key to value; return this }
        fun remove(key: String): Editor { changes += key to null; return this }
        fun commit(): Boolean {
            if (changes.any { it.first == nodellm.core.RememberedModel.KEY } && refusedRememberedWrites > 0) { refusedRememberedWrites--; return false }
            changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
            return true
        }
    }
}
class FixtureResolver {
    fun openInputStream(uri: android.net.Uri): java.io.InputStream? = error("Unexpected import")
}
class FixtureContext(val filesDir: File) : android.content.Context() {
    val cacheDir = File(filesDir, "cache").also { check(it.mkdir()) }
    val manager = android.app.ActivityManager()
    val connectivity = android.net.ConnectivityManager()
    val contentResolver = FixtureResolver()
    override fun <T> getSystemService(type: Class<T>): T {
        check(type == android.app.ActivityManager::class.java || type == android.net.ConnectivityManager::class.java)
        return type.cast(if (type == android.app.ActivityManager::class.java) manager else connectivity)
    }
}
class FixtureSecret { fun read(): String? = null }
/** The model task of the product ModelTask: its state decides whether a load or an import is running. */
class FixtureTask { var state = "READY"; fun view() = mapOf("state" to state) }
/** Records prompt-cache cleanups with whether the model file still existed at that moment (the cleanup must run first). */
class FixturePrefixCache {
    val removals = mutableListOf<Pair<String, Boolean>>()
    fun removeFilesOf(file: File): Int { removals += file.name to file.exists(); return 0 }
}
class NativeBackend {
    var mutationAttempts = 0
    val prefix = FixturePrefixCache()
    var nativeLoads = 0
    var closes = 0
    /** Set by a check that exercises the successful native load; the loaded context is then recorded. */
    var acceptLoads = false
    var loadedContext: Int? = null
    private fun refuse(): Nothing { mutationAttempts++; error("Unexpected native mutation") }
    companion object { const val DEFAULT_SYSTEM_PROMPT = "Synthetic host fixture" }
    val models = emptyList<ModelCapabilities>()
    val memorySnapshot = emptyMap<String, Any?>()
    fun prefetchStats(): Map<String, Any?> = emptyMap()
    var loadedDevice = nodellm.core.InferenceDevice.CPU
    val loadedKvCache = KvCacheMode.F16
    var loadedValueCache = KvCacheMode.F16
    val loadedKv: KvFormat get() = KvFormat(loadedKvCache, loadedValueCache)
    val loadedThreads = 1
    val loadedThreadsBatch = 1
    var loadedStreaming = false
    var loadedWeightsInRam = false
    var loadedFile: File? = null
    val loadedBatch = nodellm.core.BatchSettings(256, 256)
    fun configureGeneration(settings: SamplingSettings, prompt: String): Unit = refuse()
    fun load(file: File, name: String, context: Int, threads: Int, settings: SamplingSettings,
             prompt: String, cache: KvCacheMode, streaming: Boolean = false, threadsBatch: Int = threads,
             batch: nodellm.core.BatchSettings = nodellm.core.BatchPlanning.resolve(0, 0, streaming), weightsInRam: Boolean = false,
             device: nodellm.core.InferenceDevice = nodellm.core.InferenceDevice.CPU, valueCache: KvCacheMode = cache) {
        nativeLoads++
        loadedValueCache = valueCache
        if (!acceptLoads) error("Unexpected native load")
        loadedContext = context
        loadedStreaming = streaming
        loadedWeightsInRam = weightsInRam && !streaming
        loadedFile = file
    }
    fun close() { closes++ }
    /** Requested parallel lanes of the last load (docs/continuous-batching.md); the fixture plans nothing. */
    var parallelRequested: Int? = null
    fun enableParallel(requested: Int, available: Long?) { parallelRequested = requested }
}
/** Same contract as the Android ParallelRequestsSetting, on the fixture preferences. */
object ParallelRequestsSetting {
    fun read(preferences: FixturePreferences): Int = preferences.getInt("parallel-requests", 1).coerceIn(1, nodellm.core.ParallelSlots.MAXIMUM)
}
/** The CPU-only device choice of the product GpuDevice: loads run once, on the CPU. */
class FixtureGpu {
    fun limit(preset: ModelPreset, kv: KvFormat, streamed: Boolean): String? = null
    fun load(sha256: String, limit: String?, loadOn: (nodellm.core.InferenceDevice) -> Unit): nodellm.core.DeviceDecision {
        loadOn(nodellm.core.InferenceDevice.CPU); return nodellm.core.DeviceDecision(nodellm.core.InferenceDevice.CPU)
    }
}
class FixtureTuning {
    fun tunedThreads(id: String): nodellm.core.ThreadSettings? = null
    fun afterLoad(id: String) {}
}

/** Warm-up is a background thread on the device; the storage checks only need the call to exist. */
class FixturePrefixWarmup { fun afterLoad() {} }
class FixtureDiffusionBackend {
    val loaded: nodellm.gateway.ImageModelInfo? = null
    fun load(file: File, id: String, name: String, family: String, threads: Int): Unit = error("Unexpected diffusion load")
    fun close() {}
}
class ModelImport(node: NodeRuntime) {
    fun load(id: String, name: String, describe: (String) -> String): Unit = error("Unexpected model import/load")
}
class FixtureStore(private val preferences: FixturePreferences) : nodellm.core.RememberedModel.Store {
    override fun read(key: String): String? = preferences.getString(key, null)
    override fun write(key: String, value: String?): Boolean {
        val editor = preferences.edit()
        if (value == null) editor.remove(key) else editor.putString(key, value)
        return editor.commit()
    }
}
/** The product ResidencyModeSetting on the fixture preferences: the default mode until a check stores another. */
object ResidencyModeSetting {
    fun read(preferences: FixturePreferences): nodellm.gateway.SpeechResidencyMode =
        nodellm.gateway.SpeechResidencyMode.parse(preferences.getString("speech-residency", null)) ?: nodellm.gateway.SpeechResidencyMode.DEFAULT
}
/** A speech engine with no native model: it only counts its closes, so a check sees whether the engine was released before a file was deleted. */
class FixtureSpeechEngine(private val closed: () -> Unit) : nodellm.gateway.SpeechToText {
    override val loaded = nodellm.gateway.SpeechModelInfo("fixture", "/models/ggml-fixture.bin", true)
    override fun transcribe(pcm: FloatArray, sampleRate: Int, language: String?, translate: Boolean) = nodellm.gateway.Transcription("ok", "en", 1, 1)
    override fun cancel() {}
    override fun close() = closed()
}
/** [procAvailable] stands in for /proc/meminfo MemAvailable (null: unreadable, so the platform manager figure is used). */
class NodeRuntime(root: File, registryFor: (File) -> ModelRegistry = { ModelRegistry(it) }, procAvailable: () -> Long? = { null }) : AutoCloseable {
    var speechEngineCloses = 0
    val context = FixtureContext(root)
    val preferences = FixturePreferences()
    val backend = NativeBackend()
    val diffusionBackend = FixtureDiffusionBackend()
    val modelPresets = ModelPresets(File(root, "presets"))
    val engine = JobEngine(PriorityScheduler(QueuePolicy()), null)
    /** The same activity rules as the product: a load or import in the model task is busy, the other work is idle here. */
    val operations = NodeActivity({ false }, { false }, { false }, { modelTask.state in setOf("IMPORTING", "LOADING") })
    val huggingFaceSecret = FixtureSecret()
    val modelTask = FixtureTask()
    val modelStorage = ModelStorage(this, registryFor, procAvailable)
    /** The real speech holder with no native library: it only reports residency, as before the first transcription. */
    val speechEngine = nodellm.gateway.SpeechEngineHolder({ null }, { modelStorage.activeSpeech().current()?.path }, { File(it).isFile }, { FixtureSpeechEngine { speechEngineCloses++ } })
    val voiceModels = VoiceModels(File(root, "voice"), HubHttp { huggingFaceSecret.read() }, { }, online = { false })
    val remembered = nodellm.core.RememberedModel(FixtureStore(preferences))
    val loadMarker = nodellm.core.LoadMarker(FixtureStore(preferences))
    val exitHistory = FixtureExitHistory()
    fun maximumModelBytes(): Long = nodellm.core.ModelSizeLimit.effective(null, modelStorage.registry.directory.usableSpace)
    val gpu = FixtureGpu()
    val tuning = FixtureTuning()
    val prefixWarmup = FixturePrefixWarmup()
    val contextSize = 2048
    val threads = 1
    val cpuTopology = nodellm.core.CpuTopologyClassifier.classify(null, 4)
    val server: Any? = null
    var notifications = 0
    fun notifyUi() { notifications++ }
    override fun close() { speechEngine.close(); engine.close() }
}
