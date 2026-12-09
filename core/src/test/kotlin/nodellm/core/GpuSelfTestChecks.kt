package nodellm.core

private class MemoryStore : RememberedModel.Store {
    val values = mutableMapOf<String, String>()
    override fun read(key: String) = values[key]
    override fun write(key: String, value: String?): Boolean { if (value == null) values.remove(key) else values[key] = value; return true }
}

private fun good(vararg changes: Pair<String, String>): String {
    var json = """{"cpu":{"prefillTps":90.0,"decodeTps":11.0,"error":null},"gpu":{"prefillTps":40.0,"decodeTps":8.5,"error":null},
        "firstTopMatch":true,"maxLogitDiff":0.4,"agreeingTokens":32,"decodeTokens":32,"promptTokens":200}"""
    for ((from, to) in changes) { check(from in json); json = json.replace(from, to) }
    return json
}

/** The GPU option is offered only after a self-test passes for this phone, driver, app build and model; every failure keeps the CPU. */
fun main() {
    val key = GpuSelfTestKey("Adreno", "E031.38", "fingerprint", "a".repeat(64), "build-1")
    check(key.id() == key.copy().id() && key.id() != key.copy(driver = "E031.45").id() && key.id() != key.copy(modelSha256 = "b".repeat(64)).id())
    check(key.id() != key.copy(fingerprint = "other").id() && key.id() != key.copy(build = "build-2").id() && key.id().length == 64)

    val pass = GpuSelfTestVerdict.judge(NativeSelfTest.parse(good()), key.id(), 5L)
    check(pass.passed && pass.reason == null && pass.gpuDecodeTps == 8.5 && pass.cpuPrefillTps == 90.0 && pass.finishedAt == 5L)
    val failures = mapOf(
        """"error":null},"gpu"""" to """"error":"boom"},"gpu"""", """"decodeTps":8.5,"error":null""" to """"decodeTps":0.0,"error":"CL_OUT_OF_RESOURCES"""",
        "\"firstTopMatch\":true" to "\"firstTopMatch\":false", "\"maxLogitDiff\":0.4" to "\"maxLogitDiff\":3.5", "\"agreeingTokens\":32" to "\"agreeingTokens\":23")
    for ((from, to) in failures) {
        val verdict = GpuSelfTestVerdict.judge(NativeSelfTest.parse(good(from to to)), key.id(), 1L)
        check(!verdict.passed && !verdict.reason.isNullOrBlank()) { from }
    }
    // Regression: with no decoded tokens the agreement gate (0 < 0) was vacuous and the verdict passed.
    val empty = GpuSelfTestVerdict.judge(NativeSelfTest.parse(good("\"agreeingTokens\":32" to "\"agreeingTokens\":0", "\"decodeTokens\":32" to "\"decodeTokens\":0")), key.id(), 1L)
    check(!empty.passed && empty.reason!!.contains("no tokens")) { "decodeTokens=0 must fail: ${empty.reason}" }
    check(GpuSelfTestVerdict.judge(NativeSelfTest.parse(good("\"agreeingTokens\":32" to "\"agreeingTokens\":24")), key.id(), 1L).passed) // exactly 75%

    val available = GpuProbe(true, "Adreno", "E031.38", 6L shl 30)
    check(DeviceChoice.blocked(GpuProbe(false, reason = "no driver"), pass) == "no driver")
    check(DeviceChoice.blocked(available, null)!!.contains("self-test first"))
    check(DeviceChoice.blocked(available, GpuSelfTestVerdict.failed(key.id(), "bad", 0L))!!.contains("bad"))
    check(DeviceChoice.blocked(available, pass, DeviceChoice.limit(true, KvCacheMode.F16))!!.contains("resident"))
    check(DeviceChoice.limit(false, KvCacheMode.Q8_0)!!.contains("F16") && DeviceChoice.limit(false, KvCacheMode.F16) == null)
    check(DeviceChoice.blocked(available, pass) == null)
    check(DeviceChoice.decide(InferenceDevice.CPU, available, pass) == DeviceDecision(InferenceDevice.CPU))
    check(DeviceChoice.decide(InferenceDevice.GPU, available, pass) == DeviceDecision(InferenceDevice.GPU))
    check(DeviceChoice.decide(InferenceDevice.GPU, available, null).let { it.device == InferenceDevice.CPU && it.reason != null })
    check(InferenceDevice.parse("gpu") == InferenceDevice.GPU && InferenceDevice.parse("cpu") == InferenceDevice.CPU && InferenceDevice.parse("npu") == null && InferenceDevice.parse(null) == null)

    // Load: a GPU failure is recorded and the same load runs on the CPU; a CPU decision never touches the GPU markers.
    val events = mutableListOf<String>()
    fun load(decision: DeviceDecision, gpuFails: Boolean) = DeviceLoad.run(decision, { device -> events += "load:$device"; if (device == InferenceDevice.GPU && gpuFails) error("CL_OUT_OF_RESOURCES") },
        { events += "started" }, { events += "finished" }, { events += "failed:$it" })
    check(load(DeviceDecision(InferenceDevice.GPU), false) == DeviceDecision(InferenceDevice.GPU) && events == listOf("started", "load:GPU", "finished")) { events.toString() }
    events.clear()
    val fallback = load(DeviceDecision(InferenceDevice.GPU), true)
    check(fallback.device == InferenceDevice.CPU && fallback.reason!!.contains("CL_OUT_OF_RESOURCES") && events == listOf("started", "load:GPU", "failed:CL_OUT_OF_RESOURCES", "finished", "load:CPU")) { events.toString() }
    events.clear()
    check(load(DeviceDecision(InferenceDevice.CPU, "why"), false) == DeviceDecision(InferenceDevice.CPU, "why") && events == listOf("load:CPU"))
    events.clear()
    check(runCatching { DeviceLoad.run(DeviceDecision(InferenceDevice.CPU), { error("boom") }, {}, {}, {}) }.isFailure) // CPU errors still surface

    // Store: a finished result is read back only for its own key; a run that never finished reads as a failure in a later process.
    val backing = MemoryStore(); val store = GpuSelfTestStore(backing)
    check(store.current(key.id(), false) == null)
    check(store.begin(key.id()))
    check(store.current(key.id(), true) == null) // running in this process: no verdict yet
    check(store.current(key.id(), false)!!.let { !it.passed && it.reason!!.contains("stopped") })
    check(store.current(key.copy(driver = "x").id(), false) == null)
    check(store.finish(pass))
    check(store.current(key.id(), false) == pass && store.current(key.copy(modelSha256 = "c".repeat(64)).id(), false) == null)
    backing.values[GpuSelfTestStore.KEY] = "{not json"
    check(store.current(key.id(), false) == null)
    println("GPU self-test checks passed: key binding, verdict thresholds, device gate, crash-during-run record")
}
