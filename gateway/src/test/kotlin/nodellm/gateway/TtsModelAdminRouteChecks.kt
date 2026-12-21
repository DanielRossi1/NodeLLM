package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** `/api/admin/models/tts*`: the license must be accepted in the request, selection merges, removal and download controls reach the repository. */
fun main() {
    val log = mutableListOf<String>()
    val repository = object : ModelRepository {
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
        override fun ttsLibrary() = mapOf<String, Any?>("packages" to emptyList<Any>())
        override fun downloadTts(packageId: String): Any { log += "download:$packageId"; return mapOf("state" to "DOWNLOADING") }
        override fun pauseTtsDownload(): Any { log += "pause"; return mapOf("state" to "PAUSING") }
        override fun resumeTtsDownload(): Any { log += "resume"; return mapOf("state" to "DOWNLOADING") }
        override fun cancelTtsDownload(): Any { log += "cancel"; return mapOf("state" to "IDLE") }
        override fun selectTts(id: String?, voice: Int?, speed: Float?, quality: String?) { log += "select:$id:$voice:$speed:$quality" }
        override fun removeTts(id: String) { log += "remove:$id" }
    }
    val control = object : NodeControl by FakeControl() { override val modelRepository: ModelRepository = repository }
    val routes = ModelAdminRoutes(control)
    fun call(method: String, path: String, body: String = "") = routes.handle(method, path, body.toByteArray())!!
    fun code(reply: Reply) = JsonParser.parseString(reply.body).asJsonObject["code"]?.asString
    val id = "11111111-1111-1111-1111-111111111111"

    check(call("GET", "/api/admin/models/tts").status == 200)
    // The license gate: absent, false, or a non-boolean acceptance never starts a download.
    for (body in listOf("""{"package":"supertonic-3-int8"}""", """{"package":"supertonic-3-int8","acceptLicense":false}""", """{"package":"supertonic-3-int8","acceptLicense":"yes"}""")) {
        val reply = call("POST", "/api/admin/models/tts/download", body)
        check(reply.status == 400 && code(reply) == "LICENSE_NOT_ACCEPTED") { "refused: $body -> ${reply.body}" }
    }
    check(log.isEmpty()) { "no download without acceptance: $log" }
    check(call("POST", "/api/admin/models/tts/download", """{"package":"supertonic-3-int8","acceptLicense":true}""").status == 202 && log.last() == "download:supertonic-3-int8")
    check(code(call("POST", "/api/admin/models/tts/download", """{"package":"supertonic-3-int8","acceptLicense":false}""")) == "LICENSE_NOT_ACCEPTED")

    check(call("POST", "/api/admin/models/tts/download/pause", "{}").status == 200 && log.last() == "pause")
    check(call("POST", "/api/admin/models/tts/download/resume", "{}").status == 202 && log.last() == "resume")
    check(call("POST", "/api/admin/models/tts/download/cancel", "{}").status == 200 && log.last() == "cancel")

    check(call("PUT", "/api/admin/models/tts", """{"id":"$id","voice":4,"speed":1.1}""").status == 200 && log.last() == "select:$id:4:1.1:null")
    check(call("PUT", "/api/admin/models/tts", """{"id":"$id","speed":0.9}""").status == 200 && log.last() == "select:$id:null:0.9:null") { "voice and speed may change alone" }
    check(call("PUT", "/api/admin/models/tts", """{"id":null}""").status == 200 && log.last() == "select:null:null:null:null")
    check(call("PUT", "/api/admin/models/tts", """{"id":"$id","quality":"high"}""").status == 200 && log.last() == "select:$id:null:null:high") { "quality is passed on" }
    for (bad in listOf("""{"id":"not-a-uuid"}""", """{"voice":1}""", """{"id":5}""", """{"id":"$id","extra":1}""", """{"id":"$id","speed":"x"}""", """{"id":"$id","quality":"ultra"}""")) {
        check(runCatching { call("PUT", "/api/admin/models/tts", bad) }.isFailure) { "refused: $bad" }
    }
    check(call("DELETE", "/api/admin/models/tts/$id").status == 200 && log.last() == "remove:$id")
    check(runCatching { call("DELETE", "/api/admin/models/tts/nope") }.isFailure)
    println("TtsModelAdminRouteChecks passed")
}
