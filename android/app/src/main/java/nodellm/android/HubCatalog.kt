package nodellm.android

import com.google.gson.JsonParser
import nodellm.gateway.JsonDepth

data class HubVariant(val repository: String, val revision: String, val path: String, val bytes: Long,
                      val sha256: String, val license: String?) {
    /** Kind of the file: "stt" for a whisper.cpp ggml model, "gguf" otherwise. */
    val kind: String get() = if (nodellm.core.ModelFileNames.isSpeechFile(path)) HubCatalog.KIND_SPEECH else HubCatalog.KIND_GGUF

    fun url() = "https://huggingface.co/${repository.split('/').joinToString("/") { HubHttp.encode(it) }}/resolve/$revision/${path.split('/').joinToString("/") { HubHttp.encode(it) }}"
}

class HubCatalog(private val http: HubHttp) {
    fun search(query: String): Map<String, Any> {
        require(query.isNotBlank() && query.length <= 100) { "Search text must be 1 to 100 characters" }
        val gguf = models("/api/models?search=${HubHttp.encode(query)}&filter=gguf&limit=20")
        // Speech repositories carry no GGUF tag: an unfiltered search keeps the whisper.cpp names; each variant is still checked.
        val speech = models("/api/models?search=${HubHttp.encode(query)}&limit=20").filter { it.id.lowercase().contains("whisper") }
        return mapOf("repositories" to (gguf + speech).distinctBy { it.id }.mapNotNull { model ->
            runCatching { repository(model.id) }.getOrNull() ?: return@mapNotNull null
            mapOf("id" to model.id, "downloads" to model.downloads, "likes" to model.likes)
        })
    }
    private data class Found(val id: String, val downloads: Long, val likes: Long)
    private fun models(path: String): List<Found> = JsonParser.parseString(http.json(path).also { JsonDepth.enforce(it) }.toString(Charsets.UTF_8)).asJsonArray.mapNotNull { value ->
        // A non-object element, a missing id or a non-numeric count skips that entry (or zeroes the count); it never fails the whole search.
        val model = value.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
        val id = text(model, "id") ?: return@mapNotNull null
        Found(id, count(model, "downloads"), count(model, "likes"))
    }
    private fun count(model: com.google.gson.JsonObject, key: String): Long = runCatching { model.get(key)?.takeIf { it.isJsonPrimitive }?.asLong }.getOrNull()?.takeIf { it >= 0 } ?: 0L
    /** Listings of pinned revisions never change: one Hub call per repository revision instead of one per estimated file. */
    private val pinned = object : LinkedHashMap<String, Map<String, Any?>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, Any?>>?) = size > 16
    }
    fun variants(repo: String, revision: String? = null): Map<String, Any?> {
        repository(repo)
        revision?.let { require(it.matches(Regex("[a-f0-9]{40}"))) { "Hugging Face revision must be a 40-character commit hash" } }
        revision?.let { key -> synchronized(pinned) { pinned["$repo@$key"] }?.let { return it } }
        return listing(repo, revision).also { result -> synchronized(pinned) { pinned["$repo@${result["revision"]}"] = result } }
    }
    private fun listing(repo: String, revision: String?): Map<String, Any?> {
        val infoPath = "/api/models/$repo" + (revision?.let { "/revision/$it" } ?: "")
        val info = JsonParser.parseString(http.json(infoPath).also { JsonDepth.enforce(it) }.toString(Charsets.UTF_8)).asJsonObject
        val sha = info.get("sha").asString.also { require(it.matches(Regex("[a-f0-9]{40}"))) { "Hugging Face returned an invalid commit hash" } }
        if (revision != null) require(sha == revision) { "Hugging Face moved the requested revision; search again" }
        val license = info.getAsJsonObject("cardData")?.get("license")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        val tree = JsonParser.parseString(http.json("/api/models/$repo/tree/$sha?recursive=true").also { JsonDepth.enforce(it) }.toString(Charsets.UTF_8)).asJsonArray
        val files = tree.mapNotNull { value ->
            // One malformed tree entry (no path or size, an unexpected shape) is skipped; it must never hide the other variants.
            val item = value.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            if (text(item, "type") != "file") return@mapNotNull null
            val path = text(item, "path") ?: return@mapNotNull null
            val name = path.substringAfterLast('/')
            val speech = nodellm.core.ModelFileNames.isWhisperName(name)
            if (!speech && !path.endsWith(".gguf", true)) return@mapNotNull null
            val bytes = item.get("size")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong?.takeIf { it >= 0 } ?: return@mapNotNull null
            val checksum = (item.get("lfs") as? com.google.gson.JsonObject)?.let { text(it, "oid") }
            val hasChecksum = checksum?.matches(Regex("[a-f0-9]{64}")) == true
            val supported = hasChecksum && (speech || !Regex("-\\d{5}-of-\\d{5}\\.gguf$", RegexOption.IGNORE_CASE).containsMatchIn(path))
            mapOf("path" to path, "bytes" to bytes, "sha256" to checksum, "supported" to supported, "kind" to if (speech) KIND_SPEECH else KIND_GGUF,
                // English-only whisper.cpp models carry ".en" before the quantization suffix; the header decides on the phone.
                "multilingual" to (speech && !Regex("\\.en([-.]|$)", RegexOption.IGNORE_CASE).containsMatchIn(name)).takeIf { speech },
                "reason" to if (supported) "" else if (speech) "A whisper.cpp model with a published SHA-256 checksum is required"
                    else "A single GGUF file with a published SHA-256 checksum is required")
        }.take(128)
        return mapOf("repository" to repo, "revision" to sha, "license" to license, "files" to files,
            "limited" to (tree.size() >= 1000), "weightsOnlyEstimate" to true)
    }
    private fun text(item: com.google.gson.JsonObject, key: String): String? = item.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    fun resolve(repo: String, revision: String, path: String): HubVariant {
        require(path.length <= 400 && path.split('/').all { it.isNotEmpty() && it !in setOf(".", "..") && '\\' !in it }) { "The model file path is not valid" }
        val listing = variants(repo, revision)
        @Suppress("UNCHECKED_CAST") val files = listing["files"] as List<Map<String, Any?>>
        val file = files.find { it["path"] == path && it["supported"] == true } ?: throw IllegalArgumentException("Variant cannot be verified or is unavailable")
        return HubVariant(repo, revision, path, file["bytes"] as Long, file["sha256"] as String, listing["license"] as? String)
    }
    companion object {
        const val KIND_GGUF = "gguf"
        const val KIND_SPEECH = "stt"
        fun repository(value: String) { require(value.matches(Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,95}/[A-Za-z0-9][A-Za-z0-9_.-]{0,95}"))) { "Invalid Hugging Face repository" } }
    }
}
