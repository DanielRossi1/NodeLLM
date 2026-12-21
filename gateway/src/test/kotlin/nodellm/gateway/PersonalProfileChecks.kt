package nodellm.gateway

import nodellm.core.*
import java.nio.file.Files

fun main() {
    val root=Files.createTempDirectory("personal-profile").toFile()
    try {
        val store=UserWorkspace(root)
        check(PersonalProfile.fields.keys.all { store.profile("a").get(it).asString=="" } && store.profile("a").get("theme").asString=="")
        val update=JsonInput.objectFrom("""{"occupation":"Engineer","expertise":"Beginner in Python","interests":"Robotics","responseStyle":"Brief examples","instructions":"Prefer metric units"}""".toByteArray())
        val profile=store.updateProfile("a",update)
        check(UserWorkspace(root).profile("a")==profile && store.profile("b").get("occupation").asString=="")
        val identity=Identity("a","client",Role.USER,Scopes.user)
        val request=WorkspaceRoutes(store).personalize(identity,GenerationRequest.parse("""{"prompt":"Help"}""".toByteArray()))
        check("Engineer" in request.parameters.personalInstructions && "Prefer metric units" in request.parameters.personalInstructions)
        check(identity.role==Role.USER && request.parameters.approvalMode=="ask")
        for(invalid in listOf("{\"occupation\":true}","{\"expertise\":null}","{\"role\":\"MASTER\"}","{\"interests\":\"${"x".repeat(601)}\"}","{\"theme\":\"neon\"}","{\"theme\":\"\"}","{\"theme\":\"${"x".repeat(17)}\"}")) {
            check(runCatching { store.updateProfile("a",JsonInput.objectFrom(invalid.toByteArray())) }.isFailure)
            check(store.profile("a")==profile)
        }
        val themed=store.updateProfile("a",JsonInput.objectFrom("""{"theme":"ocean"}""".toByteArray()))
        check(themed.get("theme").asString=="ocean" && UserWorkspace(root).profile("a").get("theme").asString=="ocean" && store.profile("b").get("theme").asString=="")
        check(store.updateProfile("a",JsonInput.objectFrom("""{"theme":"system"}""".toByteArray())).get("theme").asString=="system")
        val full=store.updateProfile("a",JsonInput.objectFrom("""{"instructions":"${"x".repeat(4000)}","interests":"${"y".repeat(600)}"}""".toByteArray()))
        check(PersonalProfile.instructions(full).length<=6000)
        // The retired auto read-aloud flag: still accepted from an old client, ignored, never stored or returned (the model speaks only in live mode).
        val retired=store.updateProfile("a",JsonInput.objectFrom("""{"speakAnswers":true}""".toByteArray()))
        check(retired.get("speakAnswers")==null && UserWorkspace(root).profile("a").get("speakAnswers")==null && store.profile("a").get("speakAnswers")==null)
        check(store.updateProfile("a",JsonInput.objectFrom("""{"speakAnswers":"yes","theme":"ocean"}""".toByteArray())).get("theme").asString=="ocean")
        check(!PersonalProfile.defaults(com.google.gson.JsonObject().apply { addProperty("speakAnswers",true) }).has("speakAnswers"))
        // Voice messages: a boolean per owner, off when absent, and only true or false is accepted.
        check(store.profile("a").get("sendVoiceMessages")==null && store.profile("b").get("sendVoiceMessages")==null)
        val sent=store.updateProfile("a",JsonInput.objectFrom("""{"sendVoiceMessages":true}""".toByteArray()))
        check(sent.get("sendVoiceMessages").asBoolean && UserWorkspace(root).profile("a").get("sendVoiceMessages").asBoolean && store.profile("b").get("sendVoiceMessages")==null)
        for(invalid in listOf("{\"sendVoiceMessages\":\"yes\"}","{\"sendVoiceMessages\":1}","{\"sendVoiceMessages\":null}")) {
            check(runCatching { store.updateProfile("a",JsonInput.objectFrom(invalid.toByteArray())) }.isFailure) { invalid }
            check(store.profile("a").get("sendVoiceMessages").asBoolean)
        }
        check(!store.updateProfile("a",JsonInput.objectFrom("""{"sendVoiceMessages":false}""".toByteArray())).get("sendVoiceMessages").asBoolean)
        // Speech language: closed set, Automatic stores "", persisted per owner and used only as the preference.
        check(store.profile("a").get("speechLanguage").asString=="" && SpeechLanguage.preferred(store.profile("a")) == null)
        val german=store.updateProfile("a",JsonInput.objectFrom("""{"speechLanguage":"de"}""".toByteArray()))
        check(german.get("speechLanguage").asString=="de" && UserWorkspace(root).profile("a").get("speechLanguage").asString=="de" && SpeechLanguage.preferred(german)=="de")
        check(SpeechLanguage.preferred(store.profile("b")) == null && store.profile("b").get("speechLanguage").asString=="")
        for(invalid in listOf("{\"speechLanguage\":\"xx\"}","{\"speechLanguage\":\"auto\"}","{\"speechLanguage\":\"english\"}","{\"speechLanguage\":7}","{\"speechLanguage\":null}")) {
            check(runCatching { store.updateProfile("a",JsonInput.objectFrom(invalid.toByteArray())) }.isFailure) { invalid }
            check(store.profile("a")==german)
        }
        check(store.updateProfile("a",JsonInput.objectFrom("""{"speechLanguage":""}""".toByteArray())).get("speechLanguage").asString=="" && SpeechLanguage.preferred(store.profile("a")) == null)
        // Chat tool choices: absent means the node default, empty means none, ids only; per owner, never a permission.
        check(store.profile("a").get("chatTools")==null)
        val chosenTools=store.updateProfile("a",JsonInput.objectFrom("""{"chatTools":"mcp.call,code.run"}""".toByteArray()))
        check(chosenTools.get("chatTools").asString=="mcp.call,code.run" && UserWorkspace(root).profile("a").get("chatTools").asString=="mcp.call,code.run" && store.profile("b").get("chatTools")==null)
        for(invalid in listOf("{\"chatTools\":\"MCP\"}","{\"chatTools\":\"mcp.call;rm\"}","{\"chatTools\":true}","{\"chatTools\":\"${"a".repeat(201)}\"}")) {
            check(runCatching { store.updateProfile("a",JsonInput.objectFrom(invalid.toByteArray())) }.isFailure) { invalid }
            check(store.profile("a").get("chatTools").asString=="mcp.call,code.run")
        }
        check(store.updateProfile("a",JsonInput.objectFrom("""{"chatTools":""}""".toByteArray())).get("chatTools").asString=="")
        println("Personal profile passed: persistence, owner isolation, optional legacy fields, bounded context and no permission elevation")
    } finally { root.deleteRecursively() }
}
