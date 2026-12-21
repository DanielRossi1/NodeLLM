package nodellm.gateway

import nodellm.core.RuntimeLimits

class ModelAdminRoutes(private val control: NodeControl) {
    fun handle(method: String, path: String, body: ByteArray): Reply? {
        if (!path.startsWith("/api/admin/models")) return null
        val models = control.modelRepository ?: return Reply.error(503, "MODEL_LIBRARY_UNAVAILABLE", "Model library unavailable")
        return when {
            path == "/api/admin/models" && method == "GET" -> Reply.json(200, models.library())
            path == "/api/admin/models/search" && method == "POST" -> Reply.json(200, models.search(JsonFields(body, setOf("query")).string("query", 100)))
            path == "/api/admin/models/variants" && method == "POST" -> Reply.json(200, models.variants(JsonFields(body, setOf("repository")).string("repository", 200)))
            path == "/api/admin/models/estimate" && method == "POST" -> {
                val fields = JsonFields(body,setOf("repository","revision","path","contextSize")); val context = fields.int("contextSize")
                require(context in 128..RuntimeLimits.MAX_CONTEXT)
                Reply.json(200,AutomaticEstimate.attach(models.estimate(fields.string("repository",200),fields.string("revision",40),fields.string("path",400),context)))
            }
            path == "/api/admin/models/download" && method == "POST" -> {
                val fields = JsonFields(body, setOf("repository", "revision", "path"))
                Reply.json(202, models.download(fields.string("repository", 200), fields.string("revision", 40), fields.string("path", 400)))
            }
            path == "/api/admin/models/download/pause" && method == "POST" -> { JsonFields(body, emptySet()); Reply.json(200, models.pauseDownload()) }
            path == "/api/admin/models/download/resume" && method == "POST" -> { JsonFields(body, emptySet()); Reply.json(202, models.resumeDownload()) }
            path == "/api/admin/models/download/cancel" && method == "POST" -> { JsonFields(body, emptySet()); Reply.json(200, models.cancelDownload()) }
            path == "/api/admin/models/orphans/delete" && method == "POST" -> {
                val names = JsonInput.objectFrom(body).also { require(it.keySet() == setOf("names")) }.getAsJsonArray("names")
                require(names.size() in 1..100 && names.all { it.isJsonPrimitive && it.asJsonPrimitive.isString })
                Reply.json(200, mapOf("freedBytes" to models.removeOrphans(names.map { it.asString }.toSet())))
            }
            path == "/api/admin/models/unload" && method == "POST" -> { JsonFields(body, emptySet()); models.unload(); Reply.json(200, mapOf("unloaded" to true)) }
            // The speech-to-text selection: {"id": "<library id>"} or {"id": null} to clear. Selecting loads nothing.
            path == "/api/admin/models/speech" && method == "PUT" -> {
                val fields = JsonInput.objectFrom(body).also { require(it.keySet() == setOf("id")) }.get("id")
                require(fields != null && (fields.isJsonNull || fields.isJsonPrimitive && fields.asJsonPrimitive.isString)) { "Speech model id must be a string or null" }
                val id = if (fields.isJsonNull) null else fields.asString.also { java.util.UUID.fromString(it) }
                models.selectSpeech(id); Reply.json(200, mapOf("selected" to (id != null)))
            }
            // Voice (text-to-speech) packages: a bundled catalog, not a Hub search. The license must be accepted in the request.
            path == "/api/admin/models/tts" && method == "GET" -> Reply.json(200, models.ttsLibrary())
            path == "/api/admin/models/tts" && method == "PUT" -> selectTts(models, body)
            path == "/api/admin/models/tts/download" && method == "POST" -> {
                val fields = JsonFields(body, setOf("package"), setOf("acceptLicense"))
                val accepted = fields.data.get("acceptLicense")
                if (accepted == null || !accepted.isJsonPrimitive || !accepted.asJsonPrimitive.isBoolean || !accepted.asBoolean)
                    Reply.error(400, "LICENSE_NOT_ACCEPTED", "Read and accept the license and use restrictions of the voice model before downloading it.")
                else Reply.json(202, models.downloadTts(fields.string("package", 64)))
            }
            path == "/api/admin/models/tts/download/pause" && method == "POST" -> { JsonFields(body, emptySet()); Reply.json(200, models.pauseTtsDownload()) }
            path == "/api/admin/models/tts/download/resume" && method == "POST" -> { JsonFields(body, emptySet()); Reply.json(202, models.resumeTtsDownload()) }
            path == "/api/admin/models/tts/download/cancel" && method == "POST" -> { JsonFields(body, emptySet()); Reply.json(200, models.cancelTtsDownload()) }
            path.startsWith("/api/admin/models/tts/") && method == "DELETE" -> {
                val id = path.removePrefix("/api/admin/models/tts/").also { java.util.UUID.fromString(it) }
                models.removeTts(id); Reply.json(200, mapOf("removed" to true))
            }
            path.startsWith("/api/admin/models/") -> {
                val id = path.removePrefix("/api/admin/models/").removeSuffix("/load").removeSuffix("/preset").removeSuffix("/memory").removeSuffix("/kv-formats").removeSuffix("/context-choice").removeSuffix("/projector-files").removeSuffix("/projector-download").removeSuffix("/projector")
                java.util.UUID.fromString(id)
                when {
                    path.endsWith("/memory") && method == "POST" -> {
                        val fields=JsonFields(body,setOf("contextSize","kvCache"),setOf("streaming","kvValueCache"));val context=fields.int("contextSize")
                        require(context in 128..RuntimeLimits.MAX_CONTEXT)
                        val streaming = fields.data.get("streaming")?.also { require(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean) }?.asBoolean ?: false
                        Reply.json(200,models.memory(id,context,nodellm.core.KvFormat.of(nodellm.core.KvCacheMode.valueOf(fields.string("kvCache",16)),fields.optionalValueCache()),streaming))
                    }
                    path.endsWith("/kv-formats") && method == "POST" -> {
                        val context = JsonFields(body, setOf("contextSize")).int("contextSize")
                        require(context in 128..RuntimeLimits.MAX_CONTEXT)
                        Reply.json(200, models.kvFormats(id, context))
                    }
                    // The slider at Load: range, default and a preview row per window, computed by the loader's own planner.
                    path.endsWith("/context-choice") && method == "GET" -> Reply.json(200, models.contextChoice(id))
                    path.endsWith("/preset") && method == "GET" -> Reply.json(200,PresetView.of(models.preset(id),models.performanceCores()))
                    // Absent optional fields keep the stored values (merge), so a partial client cannot reset thread planning.
                    path.endsWith("/preset") && method == "PUT" -> { models.savePreset(id,SamplingJson.preset(JsonInput.objectFrom(body),models.preset(id))); Reply.json(200,mapOf("saved" to true)) }
                    path.endsWith("/load") && method == "POST" -> {
                        // With contextSize the chosen window is saved in the preset first; the loader then places the weights for it.
                        val fields = JsonFields(body, emptySet(), setOf("contextSize"))
                        if (fields.has("contextSize")) models.loadWithContext(id, fields.int("contextSize")) else models.load(id)
                        Reply.json(202, mapOf("loading" to true))
                    }
                    // Projector (mmproj): the master associates, downloads and removes the association; model and projector files stay.
                    path.endsWith("/projector") && method == "PUT" -> { models.linkProjector(id, JsonFields(body, setOf("projectorId")).string("projectorId", 36).also { java.util.UUID.fromString(it) }); Reply.json(200, mapOf("linked" to true)) }
                    path.endsWith("/projector") && method == "DELETE" -> { models.unlinkProjector(id); Reply.json(200, mapOf("unlinked" to true)) }
                    path.endsWith("/projector-files") && method == "GET" -> Reply.json(200, models.projectorOffers(id))
                    path.endsWith("/projector-download") && method == "POST" -> { val fields = JsonFields(body, setOf("repository", "revision", "path"))
                        Reply.json(202, models.downloadProjector(id, fields.string("repository", 200), fields.string("revision", 40), fields.string("path", 400))) }
                    path == "/api/admin/models/$id" && method == "DELETE" -> { models.remove(id); Reply.json(200, mapOf("removed" to true)) }
                    else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported")
                }
            }
            else -> Reply.error(404, "NOT_FOUND", "Model operation unavailable")
        }
    }

    /** `{"id": "<installed package id>" | null, "voice": 0.., "speed": 0.8..1.3}`; voice and speed default to the stored values. */
    private fun selectTts(models: ModelRepository, body: ByteArray): Reply {
        val json = JsonInput.objectFrom(body)
        require(json.keySet().containsAll(setOf("id")) && json.keySet().all { it in setOf("id", "voice", "speed", "quality") }) { "Unexpected fields" }
        val id = json.get("id")
        require(id != null && (id.isJsonNull || id.isJsonPrimitive && id.asJsonPrimitive.isString)) { "Voice model id must be a string or null" }
        if (id.isJsonNull) { models.selectTts(null, null, null, null); return Reply.json(200, mapOf("selected" to false)) }
        val voice = json.get("voice")?.let { WholeNumber.int(it, "voice") }
        val speed = json.get("speed")?.let { require(it.isJsonPrimitive && it.asJsonPrimitive.isNumber) { "speed must be a number" }; it.asFloat }
        val quality = json.get("quality")?.let { require(it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString in nodellm.core.TtsQuality.all) { "quality must be one of ${nodellm.core.TtsQuality.all.joinToString()}" }; it.asString }
        models.selectTts(id.asString.also { java.util.UUID.fromString(it) }, voice, speed, quality)
        return Reply.json(200, mapOf("selected" to true))
    }
}
