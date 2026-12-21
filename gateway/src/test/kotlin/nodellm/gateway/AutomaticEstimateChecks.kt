package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** `/api/admin/models/estimate` also carries the Automatic verdict: the preset a new model gets, not only the fixed-context estimate. */
fun main() {
    val mib = 1L shl 20
    val model = ModelDescriptor("llama", "Mini", "Q4_K_M", listOf("text"), 131072, 1_561_318_368, layers = 42, keyDimensions = 128, valueDimensions = 128, kvHeads = 2)
    fun memory(free: Long) = mapOf<String, Any?>("ramAvailableBytes" to free, "totalRamBytes" to 8192 * mib, "ownCreditBytes" to 0L, "contextSize" to 2048, "fit" to "LIKELY_FITS")
    val repository = object : ModelRepository {
        var free = 6144 * mib
        override fun estimate(repository: String, revision: String, path: String, context: Int): Any = mapOf("descriptor" to model, "memory" to memory(free), "notLoadable" to null)
        override fun library() = emptyMap<String, Any?>()
        override fun search(query: String): Any = Unit
        override fun variants(repository: String): Any = Unit
        override fun download(repository: String, revision: String, path: String): Any = Unit
        override fun pauseDownload(): Any = Unit
        override fun resumeDownload(): Any = Unit
        override fun cancelDownload(): Any = Unit
        override fun load(id: String) {}
        override fun unload() {}
        override fun remove(id: String) {}
    }
    val routes = ModelAdminRoutes(object : NodeControl by FakeControl() { override val modelRepository: ModelRepository = repository })
    fun estimate(): com.google.gson.JsonObject =
        JsonParser.parseString(routes.handle("POST", "/api/admin/models/estimate", """{"repository":"o/r","revision":"${"a".repeat(40)}","path":"m.gguf","contextSize":2048}""".toByteArray())!!.body).asJsonObject

    val roomy = estimate()["automatic"].asJsonObject
    check(roomy["fit"].asString == "LIKELY_FITS" && roomy["contextSize"].asInt == RuntimeLimits.AUTOMATIC_CONTEXT_CAP && roomy["maximumTokens"].asInt > 0) { "automatic context from free RAM: $roomy" }
    check(estimate().has("memory")) { "the fixed-context estimate stays" }
    // Same limits the loader computes for the same inputs: the verdict is not a second rule.
    val direct = AutomaticLimits.compute(model, KvFormat.F16, 6144 * mib, null, false, 8192 * mib)
    check(roomy["contextSize"].asInt == direct.contextSize && roomy["maximumTokens"].asInt == direct.maximumTokens) { "matches AutomaticLimits" }
    repository.free = 100 * mib
    val tight = estimate()["automatic"].asJsonObject
    check(tight["fit"].asString == "INSUFFICIENT") { "no RAM: $tight" }
    // Speech and projector results carry no chat-model Automatic verdict.
    check(AutomaticEstimate.attach(mapOf("kind" to "stt", "memory" to memory(mib))) == mapOf("kind" to "stt", "memory" to memory(mib)))
    check(!(AutomaticEstimate.attach(mapOf("descriptor" to model, "memory" to memory(6144 * mib), "projector" to mapOf("x" to 1))) as Map<*, *>).containsKey("automatic"))
    println("AutomaticEstimateChecks passed: estimate carries the Automatic verdict from the loader's own limits")
}
