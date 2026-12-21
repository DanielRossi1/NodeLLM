package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.Identity
import nodellm.core.QueueFull

/**
 * Image generation routes: the chat template's submit/poll/read flow and the standard
 * images-endpoint shape (`/v1/images/generations`). Reads are owner-scoped through the store; submits need the inference scope like attachments.
 */
class ImageRoutes(private val engine: ImageEngine?, private val attachments: Attachments?,
                  /** Blocking `/v1/images/generations` calls one key may hold at once (each holds an HTTP worker for the whole generation). */
                  private val calls: ConcurrencyGate = ConcurrencyGate(CALLS_PER_KEY)) {
    private val imagePath = Regex("/api/images/([0-9a-f-]{36})")

    fun handle(identity: Identity, method: String, path: String, type: String?, body: ByteArray): Reply? {
        val standardImages = path == "/v1/images/generations"
        if (!standardImages && path != "/api/images/generate" && !imagePath.matches(path)) return null
        val engine = engine ?: return Reply.error(503, "IMAGES_UNAVAILABLE", "Image generation is unavailable on this runtime.")
        val attachments = attachments ?: return Reply.error(503, "IMAGES_UNAVAILABLE", "Image generation is unavailable on this runtime.")
        if ("inference:submit" !in identity.scopes) return Reply.error(403, "SCOPE_REQUIRED", "The key cannot generate images.")
        return try {
            when {
                standardImages && method == "POST" -> standardImagesGenerate(identity, engine, attachments, type, body)
                path == "/api/images/generate" && method == "POST" -> internalGenerate(identity, engine, type, body)
                path == "/api/images/generate" || standardImages -> Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
                method == "GET" -> readImage(identity, attachments, path)
                else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
            }
        } catch (_: QueueFull) {
            Reply.error(429, "QUEUE_FULL", "The image queue is full. Try again later.")
        } catch (error: IllegalArgumentException) {
            Reply.error(400, "INVALID_IMAGE_REQUEST", error.message ?: "Invalid image request.")
        } catch (_: IdentityRevoked) {
            identityRevoked()
        } catch (error: IllegalStateException) {
            if (error.message?.contains("No image model") == true) Reply.error(503, "MODEL_NOT_LOADED", "No image model is loaded.")
            else Reply.error(503, "ENGINE_UNAVAILABLE", "Image generation is unavailable.")
        }
    }

    private fun internalGenerate(identity: Identity, engine: ImageEngine, type: String?, body: ByteArray): Reply {
        if (type?.substringBefore(';') != "application/json") return Reply.error(415, "JSON_REQUIRED", "application/json is required.")
        val fields = JsonFields(body, setOf("prompt"), setOf("negativePrompt", "width", "height", "steps", "cfgScale", "seed", "sampler", "scheduler"))
        val request = ImageGenerationRequest(
            prompt = fields.string("prompt", 1000),
            negativePrompt = if (fields.has("negativePrompt")) fields.string("negativePrompt", 1000) else "",
            width = if (fields.has("width")) fields.int("width") else 512,
            height = if (fields.has("height")) fields.int("height") else 512,
            steps = if (fields.has("steps")) fields.int("steps") else 20,
            cfgScale = if (fields.has("cfgScale")) fields.data.get("cfgScale").let { require(it.isJsonPrimitive && it.asJsonPrimitive.isNumber); it.asDouble } else 7.0,
            seed = if (fields.has("seed")) fields.long("seed") else -1,
            sampler = if (fields.has("sampler")) fields.string("sampler", 32) else "euler_a",
            scheduler = if (fields.has("scheduler")) fields.string("scheduler", 32) else "auto",
        )
        val job = engine.submit(identity, request)
        return Reply.json(202, engine.result(identity, job.id) ?: mapOf("id" to job.id, "state" to "QUEUED"))
    }

    private fun readImage(identity: Identity, attachments: Attachments, path: String): Reply {
        val id = imagePath.matchEntire(path)!!.groupValues[1]
        val preview = attachments.images.preview(identity.userId, id) ?: return Reply.error(404, "IMAGE_NOT_FOUND", "Image unavailable.")
        return Reply.json(200, preview)
    }

    private fun standardImagesGenerate(identity: Identity, engine: ImageEngine, attachments: Attachments, type: String?, body: ByteArray): Reply {
        if (type?.substringBefore(';') != "application/json") return Reply.error(415, "JSON_REQUIRED", "application/json is required.")
        val data = JsonInput.objectFrom(body)
        val request = standardImagesRequest(data)
        val held = identity.role != nodellm.core.Role.MASTER
        if (held && !calls.tryAcquire(identity.clientId)) return ConcurrencyGate.refusal("IMAGE_CONCURRENCY_LIMIT",
            "This key already has $CALLS_PER_KEY image request running. Wait for it to finish, or use /api/images/generate and poll.")
        try { return awaitImage(identity, engine, attachments, engine.submit(identity, request)) } finally { if (held) calls.release(identity.clientId) }
    }

    /** Waits for the job this route submitted; when the client disconnects the job is cancelled instead of running on unread. */
    private fun awaitImage(identity: Identity, engine: ImageEngine, attachments: Attachments, job: nodellm.core.Job): Reply {
        val deadline = System.currentTimeMillis() + WAIT_MILLIS
        while (System.currentTimeMillis() < deadline) {
            if (!ClientPresence.connected()) { engine.cancelOwn(identity, job.id); return clientGone() }
            val result = engine.submittedResult(identity, job.id) ?: break
            when (result["state"]) {
                "COMPLETED" -> {
                    val imageId = result["imageId"] as? String ?: return Reply.error(503, "ENGINE_UNAVAILABLE", "Generated image is unavailable.")
                    val preview = attachments.images.preview(identity.userId, imageId) ?: return Reply.error(503, "ENGINE_UNAVAILABLE", "Generated image is unavailable.")
                    return Reply.json(200, mapOf(
                        "created" to System.currentTimeMillis() / 1000,
                        "data" to listOf(mapOf("b64_json" to preview["base64"])),
                    ))
                }
                "FAILED", "INTERRUPTED", "CANCELLED" -> return Reply.error(503, "ENGINE_UNAVAILABLE", result["error"] as? String ?: ImageNotes.FAILED)
                else -> Thread.sleep(200)
            }
        }
        return Reply.error(503, "GENERATION_TIMEOUT", "Image generation is still running; poll /api/jobs/${job.id} for its result.")
    }

    private fun standardImagesRequest(data: JsonObject): ImageGenerationRequest {
        fun text(key: String): String? = data.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        fun number(key: String): Double? = data.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble
        val prompt = text("prompt")?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("A prompt is required.")
        require((data.get("n")?.let { WholeNumber.long(it, "n") } ?: 1L) == 1L) { "Only n=1 is supported." }
        val format = text("response_format") ?: "b64_json"
        require(format == "b64_json") { "Only b64_json is supported." }
        val size = text("size") ?: "512x512"
        val parts = size.split('x'); require(parts.size == 2) { "size must look like 512x512." }
        val width = parts[0].toIntOrNull() ?: throw IllegalArgumentException("size must look like 512x512.")
        val height = parts[1].toIntOrNull() ?: throw IllegalArgumentException("size must look like 512x512.")
        return ImageGenerationRequest(
            prompt = prompt,
            negativePrompt = text("negative_prompt") ?: "",
            width = width, height = height,
            steps = data.get("steps")?.let { WholeNumber.long(it, "steps") }?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt() ?: 20,
            cfgScale = number("cfg_scale") ?: 7.0,
            seed = data.get("seed")?.let { WholeNumber.long(it, "seed") } ?: -1,
            sampler = text("sampler") ?: "euler_a",
            scheduler = text("scheduler") ?: "auto",
        )
    }

    companion object {
        private const val WAIT_MILLIS = 600_000L
        const val CALLS_PER_KEY = 1
    }
}
