package nodellm.android

import android.content.Context
import nodellm.core.*
import nodellm.gateway.*
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

class NodeRuntime(val context: Context) {
    /** The app on the phone is always master; it has no transferable bearer secret. */
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    val keys = KeyStorage(context).registry()
    val preferences = context.getSharedPreferences("node-config", Context.MODE_PRIVATE)
    /** The last model the master chose; kept through an unload for parked master requests. */
    val remembered = nodellm.core.RememberedModel(PreferenceStore(preferences))
    /** Names the file whose native load is running, so a load the system kills is not retried at the next start. */
    val loadMarker = nodellm.core.LoadMarker(PreferenceStore(preferences))
    /** Recent exits of this app, used to tell an interrupted load apart from a memory kill (API 30+). */
    val exitHistory = ProcessExitHistory(context)
    /** Inference device choice (CPU, or GPU after the on-device self-test); docs/inference-device.md. */
    val gpu = GpuDevice(this)
    val queuePolicy = QueuePolicy(keys::priority, NodePreferences.endpointLevels(preferences)) { levels ->
        check(NodePreferences.saveEndpointLevels(preferences, levels)) { "Could not save priorities" }
    }
    init { NodePreferences.migrateMcpDiscovery(preferences, nodellm.gateway.McpFindTool.NAME) }
    val toolPolicy = ToolPolicy(masterOnly = setOf(nodellm.gateway.McpFindTool.NAME, nodellm.gateway.McpCallTool.NAME),
        initialRules = mapOf(nodellm.gateway.CodeRunTool.NAME to Decision.ASK, "web.search" to Decision.ALLOW, "web.fetch" to Decision.ALLOW, nodellm.gateway.UserQuestion.NAME to Decision.ALLOW, nodellm.gateway.CsvTool.NAME to Decision.ALLOW, nodellm.gateway.DocumentReadTool.NAME to Decision.ALLOW, nodellm.gateway.ProjectWriteTool.NAME to Decision.ASK, nodellm.gateway.ProjectWriteTool.READ to Decision.ALLOW, nodellm.gateway.ProjectListTool.NAME to Decision.ALLOW, nodellm.gateway.ProjectDeleteTool.NAME to Decision.ASK, nodellm.gateway.ProjectMoveTool.NAME to Decision.ASK, nodellm.gateway.BuiltinSkills.NAME to Decision.ALLOW,
        nodellm.gateway.ProjectEditTool.NAME to Decision.ASK, nodellm.gateway.ChatSearchTool.NAME to Decision.ALLOW, nodellm.gateway.ModelSkills.CREATE to Decision.ASK,
        nodellm.gateway.KnowledgeSearchTool.NAME to Decision.ALLOW, nodellm.gateway.ChartTool.NAME to Decision.ALLOW, nodellm.gateway.DiagramTool.NAME to Decision.ALLOW, nodellm.gateway.WebImageSearchTool.NAME to Decision.ALLOW, nodellm.gateway.BuiltinSkills.RUN to Decision.ALLOW, nodellm.gateway.McpFindTool.NAME to nodellm.gateway.McpFindTool.DEFAULT_DECISION, nodellm.gateway.McpCallTool.NAME to Decision.ASK, nodellm.gateway.DeepResearch.NAME to Decision.ALLOW, nodellm.gateway.MathTool.NAME to Decision.ALLOW) +
        nodellm.gateway.BrowserTool.NAMES.associateWith { if (it == "browser.type") Decision.ASK else Decision.ALLOW } + NodePreferences.toolRules(preferences)) { rules ->
        check(NodePreferences.saveToolRules(preferences, rules)) { "Could not save tool policies" }
    }
    val backend = NativeBackend().also { CpuBackend.prepare(context); it.prefix.directory = java.io.File(context.filesDir, "prompt-cache"); it.prefix.contentHash = { file -> modelStorage.registry.byFile(file.name)?.sha256 } }
    /** Thermal band for the native decode loop (started by the service) and the ADPF hint session of the single-sequence path. */
    val thermal by lazy { ThermalGovernor(context) }
    private val trimmer by lazy { EngineTrim(backend) { engine.idle() } }
    init { backend.hints = AdpfHints(context, { backend.handle.takeIf { it != 0L }?.let(NativeRuntimeJni::nativeWorkerTids) ?: IntArray(0) }) { thermal.band } }
    fun trimMemory(level: Int) { trimmer.onTrimMemory(level); trimSpeech(level) }
    /** Memory pressure while the app is in the background or the system is short of RAM: an unused speech engine goes first (it reloads on demand). */
    private fun trimSpeech(androidLevel: Int) {
        val low = androidLevel in android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW..android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (!low && androidLevel < android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) return // UI hidden alone is not memory pressure
        if (speechEngine.trim()) android.util.Log.i("NodeLLM.Speech", "stt unloaded on memory trim (Android level $androidLevel)")
    }
    private val active: (Identity) -> Boolean = { it == master || keys.active(it) }
    val activity = ActivityStore(java.io.File(context.filesDir,"activity"))
    /** Wakes the remembered model for master requests parked without a model; every outcome is logged or reported to them. */
    private val parkedWake: nodellm.core.ParkedModelWake = nodellm.core.ParkedModelWake(remembered, { modelStorage.registry.list() },
        { modelTask.state in setOf("IMPORTING", "LOADING") || engine.switchingModel() },
        { work -> Thread({ work() }, "nodellm-model-wake").apply { isDaemon = true }.start() },
        { target -> modelStorage.load(target.id) },
        { message -> if (engine.models.isEmpty()) engine.failWaiting(message) },
        { line -> android.util.Log.i("NodeLLM", line) },
        // Another switch or request in progress clears by itself; the wake retries it. Other load errors are final.
        transient = { it is NodeBusy || it is ModelSwitchBusy }, loaded = { engine.models.isNotEmpty() })
    val engine: JobEngine = JobEngine(PriorityScheduler(queuePolicy), backend, active,
        admission = { identity, request -> if (identity == master) TokenLease {} else keys.reserve(identity, request.parameters.maximumTokens) },
        measured = { identity, sample -> activity.record(identity.userId, sample) },
        // A master request parked without a model loads the remembered model in the background, never on the caller's thread.
        modelWanted = { parkedWake.wake() },
        queuesWithoutModel = true)
    private val diagnostics = NodeDiagnostics(this)
    /** Refused tool calls and generation steps: one logcat line each with sizes, reasons and digests, never prompt or output text.
     *  Debug builds add one line per rejected argument set (tool, field names, reason; no values). */
    init {
        ToolCallDiagnostics.sink = { android.util.Log.w("NodeLLM", it) }
        GenerationStepLog.sink = { android.util.Log.i("NodeLLM", it) }
        if ((context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            ToolCallDiagnostics.argumentSink = { android.util.Log.w("NodeLLM", it) }
    }
    val searchSecret = SearchSecret(context)
    val huggingFaceSecret = EncryptedSecret(context, "huggingface", "nodellm-hf-secret")
    val attachments=Attachments(AttachmentStore(java.io.File(context.filesDir,"attachments")),AndroidAttachmentPreparer(context) { modelStorage.vision.unavailable() })
    val diffusionBackend = NativeDiffusionBackend(context); val imageEngine = nodellm.gateway.ImageEngine(diffusionBackend, attachments, engine, authorized = active); val workspace = UserWorkspace(java.io.File(context.filesDir, "workspace"),attachments.store) // single-file diffusion models (SD 1.x/SDXL), mutually exclusive with the text engine
    /** No packaged guides are shipped: their operational rules live in NodeInstructions.HARNESS. Learned user skills still use this registry. */
    val modelSkills = nodellm.gateway.ModelSkills(java.io.File(context.filesDir, "model-skills"))
    val skillOverrides = NodeSkillStores.overrides(context)
    val builtinSkills = nodellm.gateway.BuiltinSkills(modelSkills) { null }
    val knowledge = nodellm.gateway.KnowledgeBase(java.io.File(context.filesDir, "knowledge"), attachments.store)
    /** Android permissions of the service bridges; MainActivity asks for them when the owner turns a service on. */
    internal val servicePermissions = AndroidServicePermissions(context)
    /** The single microphone gate (visible app, one recording at a time): the microphone tools and hands-free capture both run inside it. */
    internal val microphoneGate = VisibleExclusive("microphone") { visible }
    /** Microphone capture for the built-in tool; hands-free uses the same gate through VoicePort. */
    private val microphoneSource = AndroidMicrophoneSource(context, servicePermissions, microphoneGate) { visible }
    val mcp = nodellm.gateway.McpServers(java.io.File(context.filesDir, "mcp"), McpSecretCodec(context),
        builtin = nodellm.gateway.BuiltinTools.standard(device = AndroidDeviceStatus(context), sources = nodellm.gateway.ServiceSources(
            calendar = AndroidCalendarSource(context, servicePermissions), contacts = AndroidContactsSource(context, servicePermissions),
            location = AndroidLocationSource(context, servicePermissions), network = AndroidNetworkSource(context), permissions = servicePermissions,
            microphone = microphoneSource,
            // Speech comes from the node's own queue (declared below, read when a call runs): the microphone tool records once, then queues one job for the master.
            transcription = nodellm.gateway.QueuedMicrophoneTranscription(microphoneSource, { speech }, { control.modelRepository.activeSpeech() }, master,
                { identity -> nodellm.gateway.SpeechLanguage.preferred(workspace.profile(identity.userId), phoneLanguage()) }),
            sensors = AndroidSensorsSource(context),
            camera = AndroidCameraSource(context, servicePermissions) { visible },
            calendarWrite = AndroidCalendarWriteSource(context, servicePermissions),
            alarms = AndroidAlarmSource(context, servicePermissions) { visible },
            sms = AndroidSmsSource(context, servicePermissions) { visible })),
        failures = JavaMcpNetwork,
        // MCP connections trust the user's own CAs from the platform store, for servers set to "userCa".
        client = { url, token, tls -> nodellm.gateway.McpClient(url, token, tls = tls, transport = nodellm.gateway.HttpMcpTransport(AndroidUserCertificates, JavaMcpNetwork)) })
    /** Model browser: an offscreen WebView in the :browser process; one live session for the whole node. */
    val browserSessions = nodellm.gateway.BrowserSessions({ AndroidBrowserEngine(context) })
    private val nodeTools = listOf(nodellm.gateway.ProjectEditTool(workspace), nodellm.gateway.ProjectListTool(workspace), nodellm.gateway.ProjectDeleteTool(workspace), nodellm.gateway.ProjectMoveTool(workspace), nodellm.gateway.ChatSearchTool(workspace),
        modelSkills.CreateTool(builtinSkills::reserved), nodellm.gateway.KnowledgeSearchTool(knowledge), nodellm.gateway.ChartTool, nodellm.gateway.DiagramTool, nodellm.gateway.WebImageSearchTool(), nodellm.gateway.MathTool,
        nodellm.gateway.McpFindTool(mcp), nodellm.gateway.McpCallTool(mcp)) + nodellm.gateway.BrowserTool.all(browserSessions)
    val toolBroker = ToolBroker(toolPolicy, AndroidTools(context, searchSecret), active, projects = workspace, skills = builtinSkills, documents = attachments.store, nodeTools = nodeTools)
    // Tool conversations span several long model turns plus an approval wait (measured 2–5 min per turn on the phone).
    val conversationStore = ConversationStore(java.io.File(context.filesDir, "conversations"))
    val conversations = ConversationEngine(engine, toolBroker, active, conversationStore, timeoutMillis = 1_800_000, builtinHints = { mcp.builtinHints() }, externalHints = { mcp.enabledExternalNames() }, attachments = attachments)
    val modelTask = ModelTask()
    val operations = NodeActivity({ !engine.idle() || !imageEngine.idle() }, conversations::busy, toolBroker::busy,
        { modelTask.state in setOf("IMPORTING", "LOADING") })
    val modelPresets = ModelPresets(java.io.File(context.filesDir,"model-presets"))
    val skills = SkillLibrary(java.io.File(context.filesDir, "skills"))
    val control = AndroidNodeControl(this)
    val prompts = PromptStore(java.io.File(context.filesDir, "prompts"))
    /** Each chat's selected guides, and the owner-keyed copies of packaged guides (see NodeSkillStores). */
    val chatSkills = NodeSkillStores.chats(context)
    val skillRoutes = NodeSkillStores.routes(builtinSkills, modelSkills, skillOverrides, chatSkills, workspace)
    /** The skill text of a master or client turn: the master's instructions, then the guides [selected] allows (null: all). */
    val skillText: (Identity, Set<String>?) -> String = { identity, selected -> listOf(skills.context(), skillRoutes.index(identity, selected)).filter { it.isNotBlank() }.joinToString("\n\n") }
    /** Erases one client's data on "forget with data"; built from the same stores the gateway serves. */
    val userData = nodellm.gateway.UserDataEraser(workspace, attachments.store, knowledge, prompts, activity, conversationStore, modelSkills, skillOverrides, chatSkills)
    /** Speech-to-text: whisper.cpp jobs on the node's global queue; the model is the master's active speech model from the library. */
    private val speechVad = AndroidSpeechVad(context)
    /** Set once the model library has been read after a cold start (see the warm-up in the last initializer). */
    private val speechRegistryRead = java.util.concurrent.atomic.AtomicBoolean(false)
    val speechEngine = nodellm.gateway.SpeechEngineHolder(AndroidSpeechLibrary::error, { control.modelRepository.activeSpeech().current()?.path }, { java.io.File(it).isFile },
        create = nodellm.gateway.whisperSpeechFactory(speechVad, ::speechThreads), keepLoaded = { modelStorage.speechResidencyDecision().keepLoaded },
        starting = { !speechRegistryRead.get() },
        // A warm-up never competes with the language model or the RAM plan: it runs only when the node is idle and the engine fits beside the main model.
        warmAllowed = { engine.idle() && modelStorage.speechResidencyDecision(nodellm.gateway.SpeechResidencyMode.AUTOMATIC).fits == true },
        log = { android.util.Log.i("NodeLLM.Speech", it) })
    val speech = nodellm.gateway.SpeechService(engine, speechEngine, speechVad, diagnose = { android.util.Log.w("NodeLLM.Speech", it) }, trace = { android.util.Log.i("NodeLLM.Speech", it) })
    /** Voice models (text-to-speech): catalog, installed packages, selection and download. Lazy: it reads [huggingFaceSecret], declared above, and [tts] reads it per call. */
    val voiceModels: VoiceModels by lazy {
        VoiceModels(java.io.File(context.filesDir, "models"), HubHttp { huggingFaceSecret.read() }, ::notifyUi, { NetworkStatus.online(context) }, { server != null },
            { !engine.idle() }, BackgroundThreads::lower, { tts.status(true) })
    }
    /** Text-to-speech: sherpa-onnx jobs on the node's global queue; the voice is the master's active voice model. */
    val ttsEngine = nodellm.gateway.TtsEngineHolder(AndroidTtsLibrary::error, object : nodellm.gateway.ActiveTtsModel {
        override fun current() = voiceModels.active.current()
    }, nodellm.gateway.sherpaSpeechFactory(::synthesisThreads, ::synthesisCpuMask), starting = { !speechRegistryRead.get() })
    val tts = nodellm.gateway.TtsService(engine, ttsEngine, diagnose = { android.util.Log.w("NodeLLM.Tts", it) }, trace = { android.util.Log.i("NodeLLM.Tts", it) })
    /** The phone's own language tag, the master's speech default when the profile says Automatic. */
    fun phoneLanguage(): String? = java.util.Locale.getDefault().toLanguageTag()

    /**
     * Whisper threads: the master's `speechThreads` setting when above 0, else the performance cores (never the lowest-clock cluster),
     * at most [nodellm.gateway.SpeechThreads.MAXIMUM] so the language model keeps the rest. Logged with every transcription.
     */
    private fun speechThreads(): Int = nodellm.gateway.SpeechThreads.plan(preferences.getInt("speechThreads", 0), nodellm.core.ThreadPlanning.performanceCores(cpuTopology))

    /** Voice synthesis threads (see [nodellm.gateway.SpeechThreads.planSynthesis]) and the CPUs they are confined to: the performance clusters. */
    private fun synthesisThreads(): Int = nodellm.gateway.SpeechThreads.planSynthesis(preferences.getInt("speechThreads", 0), nodellm.core.ThreadPlanning.performanceCores(cpuTopology))
    private fun synthesisCpuMask(): Long = nodellm.gateway.TtsCpuSets.performanceMask(cpuTopology)

    val gateway = Gateway(keys, engine, workspace = workspace, phoneLanguage = ::phoneLanguage,
        tools = toolBroker, conversations = conversations, skillContext = skillText, skills = skillRoutes,
        admin = AdminRoutes(keys, engine, queuePolicy, toolPolicy, control, userData, conversations, nodellm.gateway.SocketCertificateProbe(JavaMcpNetwork)),
        attachments = attachments, activity = activity, prompts = prompts, knowledge = knowledge, images = imageEngine, speech = speech, tts = tts,
        activeSpeech = object : nodellm.gateway.ActiveSpeechModel {
            /** Read per request, never at construction: [modelStorage] is declared below and is still null while this class initializes. */
            override fun current() = control.modelRepository.activeSpeech().current()
        }, nodeInfo = { diagnostics.snapshot() })
    /** Set by the visible activity: opens the system file picker for a model. */
    @Volatile var modelPicker: (() -> Unit)? = null
    /** Set by the visible activity: shows the Android permission prompt of one built-in service bridge. */
    @Volatile var servicePermissionPrompt: ((nodellm.gateway.BuiltinService) -> Unit)? = null
    /** Set by the visible activity: tells the master UI that node state changed. */
    @Volatile var uiListener: (() -> Unit)? = null
    /** True while MainActivity is resumed: phone notifications are posted only when the app is not in front. */
    @Volatile var foreground = false
    /** True from MainActivity onStart to onStop: Android grants microphone and camera to a visible app, which stays visible under a system dialog. */
    @Volatile var visible = false
    /** Set by MainActivity: closes the visible app when the node is stopped. */
    @Volatile var exitListener: (() -> Unit)? = null
    @Volatile var server: AndroidServer? = null
    @Volatile var status: String = "Server starting"
    val modelStorage = ModelStorage(this)
    val tuning = ThreadTuning(this)
    val prefixWarmup = PrefixWarmup(this, nodellm.gateway.InteractiveSignals { microphoneGate.isHeld })
    val serverPort: Int get() = preferences.getInt("port", ServerPorts.DEFAULT).takeIf { it in 1024..65535 } ?: ServerPorts.DEFAULT
    val contextSize get() = preferences.getInt("context-size", 2048)
    private val topologyProvider = nodellm.core.CpuTopologyProvider(SysfsCpuFrequencySource(), Runtime.getRuntime().availableProcessors())
    val cpuTopology get() = topologyProvider.current()
    /** Manual "threads" from earlier versions is kept; without it, decode threads follow the performance clusters. */
    val threads get() = preferences.getInt("threads", nodellm.core.ThreadPlanning.decodeThreads(cpuTopology))

    init {
        NodePreferences.migratePort(preferences); backend.systemPrompt = preferences.getString("system-prompt", null) ?: backend.systemPrompt
        backend.harnessPrompt = preferences.getString("harness-prompt", null)?.takeIf { it.isNotBlank() } ?: backend.harnessPrompt; backend.compactionEnabled = preferences.getBoolean("compaction-enabled", false)
    }

    /** Startup housekeeping: runs whose chat or project is gone are removed off the UI thread; a repeat finds nothing new. */
    init { Thread({ runCatching { nodellm.gateway.removeOrphanRuns(conversations, workspace) }
        .onSuccess { android.util.Log.i("NodeLLM", "Orphan run sweep: removed=${it.removed} kept=${it.kept}") }
        .onFailure { android.util.Log.w("NodeLLM", "Orphan run sweep failed: ${it.javaClass.simpleName}: ${it.message}") } }, "nodellm-run-sweep").apply { isDaemon = true; start() } }

    /** Last initializer: the download network callback may reach downloads and modelStorage, so it starts only after both exist. */
    init { control.modelRepository.startNetworkWatch() }

    /** Reads the model library off the request threads; until it is done speech reports STARTING instead of "no model". */
    init { Thread({ runCatching { control.modelRepository.activeSpeech().current() }; speechRegistryRead.set(true) }, "nodellm-speech-warmup").apply { isDaemon = true }.start() }

    fun notifyUi() { uiListener?.invoke() }

    /** Download and import cap: the master's explicit value when set, else the automatic cap from free storage. */
    fun maximumModelBytes(): Long = nodellm.core.ModelSizeLimit.effective(
        preferences.takeIf { it.contains("maximum-model-bytes") }?.getLong("maximum-model-bytes", 0L), modelStorage.registry.directory.usableSpace)

    fun addresses(): List<String> = Collections.list(NetworkInterface.getNetworkInterfaces())
        .flatMap { Collections.list(it.inetAddresses) }
        .filter { !it.isLoopbackAddress && it is Inet4Address }.mapNotNull { it.hostAddress }.distinct()

    fun urls(): List<String> = server?.let { instance ->
        addresses().map { "https://$it:${instance.listeningPort}" }
    } ?: emptyList()
}
