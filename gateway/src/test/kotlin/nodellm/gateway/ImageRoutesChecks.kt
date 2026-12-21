package nodellm.gateway

import nodellm.core.*
import com.google.gson.JsonParser
import java.nio.file.Files
import java.util.Base64

/** Image generation routes over a fake backend: scopes, validation, owner isolation and the standard images shape. */
fun main() {
    val folder = Files.createTempDirectory("node-images").toFile()
    val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 0x49, 0x48, 0x44, 0x52, 0, 0, 2, 0, 0, 0, 2, 0, 8, 2, 0, 0, 0, 9, 9, 9, 9)
    val backend = object : ImageBackend {
        @Volatile var last: ImageGenerationRequest? = null
        override val loaded = ImageModelInfo("sd15", "SD 1.5 fixture", "sd1")
        override fun generate(request: ImageGenerationRequest, cancelled: () -> Boolean, onProgress: (Int, Int) -> Unit): ByteArray {
            last = request
            onProgress.invoke(request.steps, request.steps)
            check(!cancelled()) { "cancelled" }
            return png
        }
        override fun cancel() {}
    }
    val shared = JobEngine(PriorityScheduler(QueuePolicy()), null) // images and chat share this one queue
    val images = ImageEngine(backend, Attachments(AttachmentStore(folder)), shared)
    try {
        val master = Identity("master", "native", Role.MASTER, Scopes.user)
        val keys = KeyRegistry()
        val a = keys.issue(master, Channel.NATIVE, "client-a", Scopes.user)
        val b = keys.issue(master, Channel.NATIVE, "client-b", Scopes.user)
        val noScope = keys.issue(master, Channel.NATIVE, "reader", setOf("jobs:read"))
        shared.let { engine ->
            val gateway = Gateway(keys, engine, images = images, limiter = RequestRateLimiter.unlimited())
            val caps = JsonParser.parseString(gateway.dispatch("GET", "/api/capabilities", "Bearer ${a.secret}", null).body).asJsonObject
            check(caps.getAsJsonObject("imageModel")?.get("family")?.asString == "sd1") { "capabilities expose the loaded image model: $caps" }
            check(gateway.dispatch("POST", "/api/images/generate", "Bearer ${noScope.secret}", "application/json", """{"prompt":"cat"}""".toByteArray()).status == 403) { "missing inference scope refused" }
            check(gateway.dispatch("POST", "/api/images/generate", "Bearer ${a.secret}", "application/json", """{"prompt":"cat","width":513}""".toByteArray()).status == 400) { "unaligned width refused" }
            check(gateway.dispatch("POST", "/api/images/generate", "Bearer ${a.secret}", "application/json", """{"prompt":"cat","width":72,"height":72}""".toByteArray()).status == 400) { "multiple of 8 but not 64 refused (latent size)" }
            val submitted = gateway.dispatch("POST", "/api/images/generate", "Bearer ${a.secret}", "application/json", """{"prompt":"a cat","negativePrompt":"blurry","width":512,"height":512,"steps":4,"cfgScale":6.5,"seed":42,"sampler":"euler"}""".toByteArray())
            check(submitted.status == 202) { "submit accepted: ${submitted.status} ${submitted.body}" }
            val jobId = JsonParser.parseString(submitted.body).asJsonObject.get("id").asString
            var result = JsonParser.parseString(gateway.dispatch("GET", "/api/jobs/$jobId", "Bearer ${a.secret}", null).body).asJsonObject
            val until = System.nanoTime() + 5_000_000_000L
            while (result.get("state").asString != "COMPLETED") {
                check(System.nanoTime() < until) { "image job did not finish: $result" }
                Thread.sleep(10)
                result = JsonParser.parseString(gateway.dispatch("GET", "/api/jobs/$jobId", "Bearer ${a.secret}", null).body).asJsonObject
            }
            val imageId = result.get("imageId").asString
            check(result.get("seed").asLong == 42L && result.get("sampler").asString == "euler") { "result echoes generation params: $result" }
            check(backend.last?.prompt == "a cat" && backend.last?.negativePrompt == "blurry") { "backend received the request" }
            val read = JsonParser.parseString(gateway.dispatch("GET", "/api/images/$imageId", "Bearer ${a.secret}", null).body).asJsonObject
            check(Base64.getDecoder().decode(read.get("base64").asString).contentEquals(png)) { "owner reads the generated PNG" }
            check(gateway.dispatch("GET", "/api/images/$imageId", "Bearer ${b.secret}", null).status == 404) { "another user's image is not readable" }
            val standardImages = gateway.dispatch("POST", "/v1/images/generations", "Bearer ${a.secret}", "application/json", """{"prompt":"a dog","size":"512x512","seed":7}""".toByteArray())
            check(standardImages.status == 200) { "standard images shape accepted: ${standardImages.status} ${standardImages.body.take(120)}" }
            val data = JsonParser.parseString(standardImages.body).asJsonObject.getAsJsonArray("data")
            check(Base64.getDecoder().decode(data[0].asJsonObject.get("b64_json").asString).contentEquals(png)) { "standard images b64_json carries the PNG" }
            check(gateway.dispatch("POST", "/v1/images/generations", "Bearer ${a.secret}", "application/json", """{"prompt":"x","n":2}""".toByteArray()).status == 400) { "n > 1 refused in v1" }
            check(gateway.dispatch("POST", "/v1/images/generations", "Bearer ${a.secret}", "application/json", """{"prompt":"x","response_format":"url"}""".toByteArray()).status == 400) { "url format refused in v1" }
            // Regression: the standard images shape reads its job through the job-read scope, so a submit-only key gave up at once with GENERATION_TIMEOUT.
            val submitOnly = keys.issue(master, Channel.NATIVE, "submit-only", setOf("inference:submit"))
            val submitOnlyReply = gateway.dispatch("POST", "/v1/images/generations", "Bearer ${submitOnly.secret}", "application/json", """{"prompt":"x"}""".toByteArray())
            check(submitOnlyReply.status == 200) { "submit-only key receives its image: ${submitOnlyReply.status} ${submitOnlyReply.body.take(160)}" }
            // Regression: seeds above 2^53 went through a double and came back rounded; a fractional n was truncated to 1.
            check(gateway.dispatch("POST", "/v1/images/generations", "Bearer ${a.secret}", "application/json", """{"prompt":"x","seed":9007199254740993}""".toByteArray()).status == 200) { "large seed accepted" }
            check(backend.last?.seed == 9007199254740993L) { "seed above 2^53 is exact: ${backend.last?.seed}" }
            check(gateway.dispatch("POST", "/v1/images/generations", "Bearer ${a.secret}", "application/json", """{"prompt":"x","n":1.5}""".toByteArray()).status == 400) { "fractional n refused" }
            // Regression: negative seeds other than the -1 sentinel were silently replaced by a random seed.
            check(gateway.dispatch("POST", "/v1/images/generations", "Bearer ${a.secret}", "application/json", """{"prompt":"x","seed":-5}""".toByteArray()).status == 400) { "negative seed refused (standard images shape)" }
            check(gateway.dispatch("POST", "/api/images/generate", "Bearer ${a.secret}", "application/json", """{"prompt":"x","seed":-5}""".toByteArray()).status == 400) { "negative seed refused (chat template)" }
        }
    } finally {
        shared.close()
        folder.deleteRecursively()
    }
    println("Image route checks passed: scopes, validation, job polling, owner isolation, standard images shape")
}
