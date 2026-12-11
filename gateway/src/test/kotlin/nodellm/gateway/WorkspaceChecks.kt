package nodellm.gateway

import nodellm.core.*
import java.io.File

fun main() {
    val root = File("build/workspace-tests").apply { deleteRecursively(); mkdirs() }
    val storage = UserWorkspace(root)
    val first = storage.updateProfile("first", JsonInput.objectFrom("""{"thinkingEffort":"high","displayName":"Mario","instructions":"Rispondi in italiano"}""".toByteArray()))
    check(first.get("thinkingEffort").asString == "high")
    check(UserWorkspace(root).profile("first") == first)
    check(storage.profile("second").get("thinkingEffort").asString == "low")
    val data = JsonInput.objectFrom("""{"title":"Test","messages":[{"type":"user","text":"hello"}]}""".toByteArray())
    val saved = storage.saveChat("first", null, data)
    val id = saved.get("id").asString
    check(UserWorkspace(root).chat("first", id) == saved)
    check(storage.chat("second", id) == null)
    check(storage.list("first").single().get("messages") == null)
    check(runCatching { storage.chat("first", "../profile") }.isFailure)
    check(runCatching { storage.updateProfile("first", JsonInput.objectFrom("""{"thinkingEffort":"extreme"}""".toByteArray())) }.isFailure)
    check(runCatching { storage.saveChat("second", id, data) }.isFailure)
    storage.archive("first", id, true); check(storage.chat("first",id)!!.get("archived").asBoolean)
    val next = storage.saveChat("first",null,data)
    val continued = storage.saveChat("first",id,data)
    check(!continued.get("archived").asBoolean && continued.get("updatedAt").asLong > next.get("updatedAt").asLong)
    check(storage.list("first").first().get("id").asString == id)
    check(runCatching { storage.archive("second",id,true) }.isFailure)
    storage.delete("first",next.get("id").asString)
    storage.updateProfile("first", JsonInput.objectFrom("""{"historyEnabled":false}""".toByteArray()))
    check(runCatching { storage.saveChat("first", null, data) }.isFailure)
    check(storage.delete("first", id)); check(storage.list("first").isEmpty())
    val master = Identity("master", "native", Role.MASTER, setOf("inference:submit", "jobs:read", "jobs:cancel"))
    val keys = KeyRegistry()
    val key = keys.issue(master, Channel.NATIVE, "first", master.scopes)
    JobEngine(PriorityScheduler(QueuePolicy()), null).use { engine ->
        val gateway = Gateway(keys, engine, workspace = storage, nodeInfo = { mapOf("private" to true) }, limiter = RequestRateLimiter.unlimited())
        check(gateway.dispatch("GET", "/api/status", "Bearer ${key.secret}", null).status == 403)
        check(!gateway.dispatch("GET", "/api/capabilities", "Bearer ${key.secret}", null).body.contains("private"))
        check(gateway.nativeDispatch(master, "GET", "/api/status", null).body.contains("private"))
        check(gateway.nativeDispatch(master, "GET", "/api/session", null).body.contains("MASTER"))
        check(runCatching { gateway.nativeDispatch(keys.authenticate(key.secret)!!, "GET", "/api/status", null) }.isFailure)
        check(runCatching { engine.adminJobs(keys.authenticate(key.secret)!!, Channel.HTTP) }.isFailure)
        val restricted = Identity("first", "restricted", Role.USER, setOf("jobs:read"))
        check(WorkspaceRoutes(storage).handle(restricted, "GET", "/api/profile", null, ByteArray(0))?.status == 403) { "workspace data requires inference:submit" }
        check(KnowledgeRoutes(null).handle(restricted, "GET", "/api/knowledge", ByteArray(0))?.status == 403) { "knowledge requires inference:submit" }
    }
    val request = GenerationRequest.parse("""{"prompt":"hello"}""".toByteArray())
    // New keys get their own random userId: the profile belongs to that identity, not to the display name.
    storage.updateProfile(keys.authenticate(key.secret)!!.userId, JsonInput.objectFrom("""{"thinkingEffort":"high","instructions":"Rispondi in italiano"}""".toByteArray()))
    val personalized = WorkspaceRoutes(storage).personalize(keys.authenticate(key.secret)!!, request)
    check(personalized.parameters.thinkingEffort == "high")
    check(personalized.parameters.personalInstructions == "Rispondi in italiano")
    check(WorkspaceRoutes(storage).personalize(keys.authenticate(key.secret)!!,
        request.copy(parameters = request.parameters.copy(thinkingEffort = "low"))).parameters.thinkingEffort == "low")
    for(flag in listOf("true","false")) {
        val metadata=JsonInput.objectFrom(("{\"type\":\"assistant\",\"text\":\"Visible answer\",\"toolReasoningPrefilled\":"+flag+"}").toByteArray())
        WorkspaceMessage.validate(metadata)
    }
    for(flag in listOf("\"true\"","1","null","{}"))check(runCatching {
        WorkspaceMessage.validate(JsonInput.objectFrom(("{\"type\":\"assistant\",\"text\":\"Answer\",\"toolReasoningPrefilled\":"+flag+"}").toByteArray()))
    }.isFailure)
    val liveMetadata=JsonInput.objectFrom("""{"title":"Live metadata","messages":[{"type":"assistant","text":"Visible answer","toolReasoningPrefilled":true}]}""".toByteArray())
    val liveChat=storage.saveChat("metadata",null,liveMetadata)
    check(UserWorkspace(root).chat("metadata",liveChat["id"].asString)!!["messages"].asJsonArray[0].asJsonObject["toolReasoningPrefilled"].asBoolean)
    println("Workspace checks passed: atomic restart persistence, isolated histories/preferences, read-only clients, native master, effort propagation")
}
