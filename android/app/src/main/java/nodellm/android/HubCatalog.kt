package nodellm.android

import com.google.gson.JsonParser
import nodellm.gateway.JsonDepth

data class HubVariant(val repository: String, val revision: String, val path: String, val bytes: Long,
                      val sha256: String, val license: String?) {
    fun url() = "https://huggingface.co/${repository.split('/').joinToString("/") { HubHttp.encode(it) }}/resolve/$revision/${path.split('/').joinToString("/") { HubHttp.encode(it) }}"
}

class HubCatalog(private val http: HubHttp) {
    fun search(query: String): Map<String, Any> {
        require(query.isNotBlank() && query.length <= 100) { "Search text must be 1 to 100 characters" }
        val data = JsonParser.parseString(http.json("/api/models?search=${HubHttp.encode(query)}&filter=gguf&limit=20").also { JsonDepth.enforce(it) }.toString(Charsets.UTF_8)).asJsonArray
        return mapOf("repositories" to data.mapNotNull { value ->
            val model = value.asJsonObject; val id = model.get("id")?.asString ?: return@mapNotNull null
            runCatching { repository(id) }.getOrNull() ?: return@mapNotNull null
            mapOf("id" to id, "downloads" to (model.get("downloads")?.asLong ?: 0), "likes" to (model.get("likes")?.asLong ?: 0))
        })
    }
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
            val item = value.asJsonObject
            if (item.get("type")?.asString != "file") return@mapNotNull null
            val path = item.get("path").asString
            if (!path.endsWith(".gguf", true)) return@mapNotNull null
            val bytes = item.get("size").asLong
            val checksum = item.getAsJsonObject("lfs")?.get("oid")?.asString
            val supported = checksum?.matches(Regex("[a-f0-9]{64}")) == true && !Regex("-\\d{5}-of-\\d{5}\\.gguf$", RegexOption.IGNORE_CASE).containsMatchIn(path)
            mapOf("path" to path, "bytes" to bytes, "sha256" to checksum, "supported" to supported,
                "reason" to if (supported) "" else "A single GGUF file with a published SHA-256 checksum is required")
        }.take(128)
        return mapOf("repository" to repo, "revision" to sha, "license" to license, "files" to files,
            "limited" to (tree.size() >= 1000), "weightsOnlyEstimate" to true)
    }
    fun resolve(repo: String, revision: String, path: String): HubVariant {
        require(path.length <= 400 && path.split('/').all { it.isNotEmpty() && it !in setOf(".", "..") && '\\' !in it }) { "The model file path is not valid" }
        val listing = variants(repo, revision)
        @Suppress("UNCHECKED_CAST") val files = listing["files"] as List<Map<String, Any?>>
        val file = files.find { it["path"] == path && it["supported"] == true } ?: throw IllegalArgumentException("Variant cannot be verified or is unavailable")
        return HubVariant(repo, revision, path, file["bytes"] as Long, file["sha256"] as String, listing["license"] as? String)
    }
    companion object {
        fun repository(value: String) { require(value.matches(Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,95}/[A-Za-z0-9][A-Za-z0-9_.-]{0,95}"))) { "Invalid Hugging Face repository" } }
    }
}
