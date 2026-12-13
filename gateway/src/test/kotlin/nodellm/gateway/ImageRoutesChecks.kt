package nodellm.gateway

import nodellm.core.*
import com.google.gson.JsonParser
import java.nio.file.Files
import java.util.Base64

/** Image generation routes over a fake backend: scopes, validation, owner isolation and the OpenAI shape. */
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
    val images = ImageEngine(backend, Attachments(AttachmentStore(folder)))
    try {
        val master = Identity("master", "native", Role.MASTER, Scopes.user)
        val keys = KeyRegistry()
        val a = keys.issue(master, Channel.NATIVE, "client-a", Scopes.user)
        val b = keys.issue(master, Channel.NATIVE, "client-b", Scopes.user)
        val noScope = keys.issue(master, Channel.NATIVE, "reader", setOf("jobs:read"))
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { engine ->
            val gateway = Gateway(keys, engine, images = images, limiter = RequestRateLimiter.unlimited())
            val caps = JsonParser.parseString(gateway.dispatch("GET", "/api/capabilities", "Bearer ${a.secret}", null).body).asJsonObject
            check(caps.getAsJsonObject("imageModel")?.get("family")?.asString == "sd1") { "capabilities expose the loaded image model: $caps" }
            check(gateway.dispatch("POST", "/api/images/generate", "Bearer ${noScope.secret}", "application/json", """{"prompt":"cat"}""".toByteArray()).status == 403) { "missing inference scope refused" }
            check(gateway.dispatch("POST", "/api/images/generate", "Bearer ${a.secret}", "application/json", """{"prompt":"cat","width":513}""".toByteArray()).status == 400) { "unaligned width refused" }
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
            val openAi = gateway.dispatch("POST", "/v1/images/generations", "Bearer ${a.secret}", "application/json", """{"prompt":"a dog","size":"512x512","seed":7}""".toByteArray())
            check(openAi.status == 200) { "OpenAI shape accepted: ${openAi.status} ${openAi.body.take(120)}" }
            val data = JsonParser.parseString(openAi.body).asJsonObject.getAsJsonArray("data")
            check(Base64.getDecoder().decode(data[0].asJsonObject.get("b64_json").asString).contentEquals(png)) { "OpenAI b64_json carries the PNG" }
            check(gateway.dispatch("POST", "/v1/images/generations", "Bearer ${a.secret}", "application/json", """{"prompt":"x","n":2}""".toByteArray()).status == 400) { "n > 1 refused in v1" }
            check(gateway.dispatch("POST", "/v1/images/generations", "Bearer ${a.secret}", "application/json", """{"prompt":"x","response_format":"url"}""".toByteArray()).status == 400) { "url format refused in v1" }
        }
    } finally {
        images.close()
        folder.deleteRecursively()
    }
    println("Image route checks passed: scopes, validation, job polling, owner isolation, OpenAI shape")
}
