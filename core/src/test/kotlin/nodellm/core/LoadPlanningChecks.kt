package nodellm.core

/** Load planning (resident, streamed or refused), the interrupted-load marker and the parked-request wake. */
fun main() {
    val mib = 1L shl 20
    val minicpm = ModelDescriptor("llama", "MiniCPM5", "Q4_K_M", listOf("text"), 131072, 1_561_318_368,
        layers = 42, keyDimensions = 128, valueDimensions = 128, kvHeads = 2,
        // Dense layout: 200 MiB fixed tensors and a ring of three 40 MiB blocks, charged with the 512 MiB headroom.
        streamLayout = StreamLayout(fixedBytes = 200 * mib, largestBlockBytes = 40 * mib, nonExpertBytes = 0, mixture = false))
    // OLMoE-like: 3.67 GiB Q4_0 weights, 16 layers of 16 full KV heads (128 KiB of F16 KV per token).
    val olmoe = ModelDescriptor("llama", "OLMoE", "Q4_0", listOf("text"), 4096, 3_940_000_000L,
        layers = 16, keyDimensions = 128, valueDimensions = 128, kvHeads = 16,
        // Golden layout from the real header (native/stream-plan.cpp rules): expert mapping needs the non-expert 288 MiB.
        streamLayout = StreamLayout(fixedBytes = 142469120L, largestBlockBytes = 244875264L, nonExpertBytes = 302376960L, mixture = true))
    // Galaxy A52s (22 Nov): about 1.9 GB MemAvailable with cached apps, 5.2 GB total RAM.
    val phoneAvailable = 1_916_092L * 1024
    val phoneTotal = 5_200_000_000L
    fun plan(available: Long, automatic: Boolean = true, context: Int = 2048, streaming: Boolean = false, loaded: AutomaticLimits.Loaded? = null,
             descriptor: ModelDescriptor = minicpm, cache: KvCacheMode = KvCacheMode.Q4_0, total: Long = phoneTotal) =
        LoadPlanner.plan(descriptor, cache, available, total, loaded, automatic, context, streaming)

    // Roomy automatic load: resident, capped context, output half the context, no notice. A 16 GB device has the share for it;
    // on 5.2 GB the share (2.6 GB) is the ceiling even with 4 GB free.
    val roomy = plan(4096 * mib, total = 16_000_000_000L)
    check(plan(4096 * mib, descriptor = minicpm.copy(bytes = 1_800_000_000L), cache = KvCacheMode.F16).context < RuntimeLimits.AUTOMATIC_CONTEXT_CAP) { "5.2 GB total caps the resident budget" }
    check(!roomy.streamed && roomy.context == RuntimeLimits.AUTOMATIC_CONTEXT_CAP && roomy.maximumTokens == RuntimeLimits.AUTOMATIC_CONTEXT_CAP / 2 && roomy.notice == null) { "$roomy" }
    // MiniCPM5 at about 1.9 GB available on 5.2 GB total: resident (the measured phone case), no notice.
    val minicpmPhone = plan(phoneAvailable, cache = KvCacheMode.F16)
    check(!minicpmPhone.streamed && minicpmPhone.notice == null && minicpmPhone.context >= AutomaticLimits.MINIMUM_CONTEXT) { "$minicpmPhone" }
    // Regression (23 Nov): 2141.7 MiB available on 5.2 GB total with F16 KV: weights + 8192 KV + margin fit the resident budget;
    // 16384 does not fit this budget, so RAM keeps 8192.
    val minicpmRoom = plan((2141.7 * mib).toLong(), cache = KvCacheMode.F16)
    check(!minicpmRoom.streamed && minicpmRoom.notice == null && minicpmRoom.context == RuntimeLimits.LEGACY_CONTEXT) { "$minicpmRoom" }
    // OLMoE 3.67 GiB: streamed (expert mapping) with the notice when 1.64 GB is free (288 MiB weights, 256 MiB KV, margin, headroom);
    // refused at 0.8 GiB, never resident.
    check(runCatching { plan(800 * mib, descriptor = olmoe, cache = KvCacheMode.F16) }.isFailure) { "OLMoE at 0.8 GiB" }
    for (available in listOf(2_000_000_000L, 2_300 * mib)) {
        val olmoePlan = plan(available, descriptor = olmoe, cache = KvCacheMode.F16)
        check(olmoePlan.streamed && olmoePlan.notice == LoadPlanner.STREAMED_NOTICE && olmoePlan.context >= AutomaticLimits.MINIMUM_CONTEXT) { "$available: $olmoePlan" }
    }
    // A 12 GB model: streamed when the KV and margin fit the free RAM, refused with the numbers when they do not.
    val huge = minicpm.copy(bytes = 12_000_000_000L)
    check(plan(3_000_000_000L, descriptor = huge, cache = KvCacheMode.F16).streamed) { "12 GB streamed" }
    val hugeRefusal = runCatching { plan(500 * mib, descriptor = huge, cache = KvCacheMode.F16) }.exceptionOrNull()
    check(hugeRefusal is IllegalStateException && hugeRefusal.message!!.contains("even with streamed weights")) { "$hugeRefusal" }
    // Tiny RAM (3 GB total, 1.9 GB free): the resident budget is 1.9 GB, below MiniCPM5 resident need, so it streams.
    val tiny = plan(phoneAvailable, total = 3_000_000_000L, cache = KvCacheMode.F16)
    check(tiny.streamed && tiny.notice == LoadPlanner.STREAMED_NOTICE) { "tiny 3 GB: $tiny" }
    // Tiny RAM with 0.5 GB free: streaming also does not fit, so the load is refused.
    check(runCatching { plan(500 * mib, total = 3_000_000_000L, cache = KvCacheMode.F16) }.isFailure) { "tiny refusal" }
    // Streaming asked for explicitly: no notice, same planned context.
    val explicit = plan(phoneAvailable, streaming = true)
    check(explicit.streamed && explicit.notice == null) { "$explicit" }
    // Nothing fits, even streamed: refusal names the RAM and the smallest need (a device this small has no resident budget).
    val refusal = runCatching { plan(300 * mib, total = 600 * mib) }.exceptionOrNull()
    check(refusal is IllegalStateException && refusal.message!!.contains("Not enough free RAM") && refusal.message!!.contains("even with streamed weights")) { "$refusal" }
    check(runCatching { plan(300 * mib, streaming = true, total = 600 * mib) }.isFailure) { "streamed refusal" }
    // Unknown KV layout: a small model whose weights fit the resident budget keeps the legacy context.
    val unknown = plan(1_900 * mib, descriptor = minicpm.copy(layers = null, bytes = 200 * mib))
    check(!unknown.streamed && unknown.context == RuntimeLimits.LEGACY_CONTEXT) { "$unknown" }
    // Unknown KV layout and weights above the resident budget: refused, never resident and never streamed.
    val unknownBig = runCatching { plan(300 * mib, descriptor = minicpm.copy(layers = null)) }.exceptionOrNull()
    check(unknownBig is IllegalStateException && unknownBig.message!!.contains("Cannot check the RAM")) { "$unknownBig" }
    check(runCatching { plan(1_900 * mib, streaming = true, descriptor = minicpm.copy(layers = null, bytes = 200 * mib)) }.isFailure) { "unknown streamed" }
    // OLMoE with the phone's measured free RAM and total: a supported layout streams with the notice, never resident.
    val olmoePhone = plan(phoneAvailable, descriptor = olmoe.copy(bytes = 3_944_815_424L, layers = 16), cache = KvCacheMode.F16)
    check(olmoePhone.streamed && olmoePhone.notice == LoadPlanner.STREAMED_NOTICE) { "olmoe phone: $olmoePhone" }

    // Manual presets: resident when the estimate says LIKELY_FITS, streamed with a notice when only streaming fits.
    val manualRoomy = plan(8192 * mib, automatic = false, context = 4096)
    check(!manualRoomy.streamed && manualRoomy.context == 4096 && manualRoomy.maximumTokens == null && manualRoomy.notice == null) { "$manualRoomy" }
    val manualTight = plan(1_700 * mib, automatic = false, context = 2048, descriptor = olmoe, cache = KvCacheMode.F16)
    check(manualTight.streamed && manualTight.context == 2048 && manualTight.notice != null) { "$manualTight" }
    check(runCatching { plan(300 * mib, automatic = false, context = 4096, total = 600 * mib) }.isFailure) { "manual refusal" }
    // Manual streamed plans need a positive streamed verdict: an unknown layout is refused, not streamed blind.
    check(runCatching { plan(800 * mib, automatic = false, context = 2048, descriptor = olmoe.copy(architecture = "unknownarch")) }.isFailure) { "manual unknown" }

    // The credited engine: a reload of the same model is charged its weights once, so it stays resident.
    val reload = plan(1_962_291_200L, loaded = AutomaticLimits.Loaded(sameModel = true, kvBytes = 352_321_536, cacheResident = true), cache = KvCacheMode.F16)
    check(!reload.streamed && reload.context == RuntimeLimits.AUTOMATIC_CONTEXT_CAP) { "$reload" }

    // Interrupted-load marker: keeps the file and start time until end, and a refused write is reported.
    val values = mutableMapOf<String, String>()
    val store = object : RememberedModel.Store {
        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String?): Boolean { if (value == null) values.remove(key) else values[key] = value; return true }
    }
    val marker = LoadMarker(store)
    check(marker.interrupted() == null && marker.begin("model-a.gguf", 5L) && marker.interrupted() == InterruptedLoad("model-a.gguf", 5L))
    check(marker.end() && marker.interrupted() == null)
    check(!LoadMarker(object : RememberedModel.Store {
        override fun read(key: String): String? = null
        override fun write(key: String, value: String?): Boolean = false
    }).begin("model-b.gguf", 6L)) { "refused write must not start a load" }

    checkParkedWake(store)
    println("Load planning checks passed: resident budget, streamed with notice, refusal, tiny RAM, manual presets, reload credit, interrupted-load marker and parked wake")
}

private fun checkParkedWake(store: RememberedModel.Store) {
    val descriptor = ModelDescriptor("llama", "A", "Q4_K_M", listOf("text"), 4096, 1000, layers = 2, keyDimensions = 64, valueDimensions = 64, kvHeads = 1)
    val a = LocalModel("id-a", "model-a.gguf", "A", 1000, "sha", descriptor, 0)
    fun wake(remembered: RememberedModel, busy: Boolean = false, registered: List<LocalModel> = listOf(a)): Triple<List<String>, List<String>, List<LocalModel>> {
        val logs = mutableListOf<String>(); val failures = mutableListOf<String>(); val loads = mutableListOf<LocalModel>()
        ParkedModelWake(remembered, { registered }, { busy }, { it() }, { loads += it }, { failures += it }, { logs += it }, waitMillis = 0).wake()
        return Triple(logs, failures, loads)
    }
    val memory = RememberedModel(store)
    check(memory.remember("model-a.gguf"))
    // Remembered and registered: the hook loads it, nothing is reported as a failure.
    val (_, failures, loads) = wake(memory)
    check(loads == listOf(a) && failures.isEmpty()) { "wake: $loads $failures" }
    // A load still running when the wait ends: the request is told why, and the reason is logged instead of skipped silently.
    val (busyLogs, busyFailures, busyLoads) = wake(memory, busy = true)
    check(busyLoads.isEmpty() && busyFailures == listOf(ParkedModelWake.BUSY_MESSAGE) && busyLogs.any { it.contains("model change is running") }) { "busy: $busyLogs $busyFailures" }
    // Nothing remembered, or the remembered file was deleted: reported, never a silent wait.
    val (_, noneFailures, noneLoads) = wake(RememberedModel(object : RememberedModel.Store {
        override fun read(key: String): String? = null
        override fun write(key: String, value: String?): Boolean = true
    }))
    check(noneLoads.isEmpty() && noneFailures == listOf(ParkedModelWake.NO_REMEMBERED_MODEL)) { "none: $noneFailures" }
    val (_, deletedFailures, _) = wake(memory, registered = emptyList())
    check(deletedFailures == listOf(ParkedModelWake.NO_REMEMBERED_MODEL)) { "deleted: $deletedFailures" }
    // A failing load ends the request with its reason.
    var failing = true
    val logs = mutableListOf<String>(); val reported = mutableListOf<String>()
    ParkedModelWake(memory, { listOf(a) }, { false }, { it() }, { if (failing) error("out of memory") }, { reported += it }, { logs += it }).wake()
    check(reported.single().contains("could not be loaded: out of memory")) { "failure: $reported" }
}
