package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.nio.file.Files

/** A legacy profile without thinkingEffort must not fail an automatic-effort request; stored preferences stay untouched. */
fun main() {
    val root = Files.createTempDirectory("legacy-effort").toFile()
    try {
        UserWorkspace(root).updateProfile("legacy", JsonInput.objectFrom("""{"occupation":"Teacher"}""".toByteArray()))
        val stored = root.walkTopDown().filter { it.isFile && it.name == "profile.json" }.single()
        val legacy = JsonParser.parseString(stored.readText()).asJsonObject.apply { remove("thinkingEffort") }
        stored.writeText(legacy.toString())
        check(!legacy.has("thinkingEffort")) { "fixture is a legacy profile" }

        val identity = Identity("legacy", "client", Role.USER, Scopes.user)
        val request = GenerationRequest.parse("""{"prompt":"Help"}""".toByteArray())
        val personalized = WorkspaceRoutes(UserWorkspace(root)).personalize(identity, request)
        check(personalized.parameters.thinkingEffort == "low") { "automatic effort falls back to the new-profile default: ${personalized.parameters.thinkingEffort}" }
        check(stored.readText() == legacy.toString()) { "the fallback does not write the stored profile" }

        val explicit = GenerationRequest.parse("""{"prompt":"Help","parameters":{"thinkingEffort":"medium"}}""".toByteArray())
        check(WorkspaceRoutes(UserWorkspace(root)).personalize(identity, explicit).parameters.thinkingEffort == "medium") { "an explicit request effort wins" }

        UserWorkspace(root).updateProfile("legacy", JsonInput.objectFrom("""{"thinkingEffort":"high"}""".toByteArray()))
        check(WorkspaceRoutes(UserWorkspace(root)).personalize(identity, request).parameters.thinkingEffort == "high") { "a stored preference is used" }

        // Damaged profiles (JSON null, a number, an unknown word, a null instruction) must not fail a turn with an exception.
        for (damaged in listOf("""{"thinkingEffort":null,"approvalMode":null,"instructions":null,"occupation":null}""",
            """{"thinkingEffort":7,"instructions":["x"]}""", """{"thinkingEffort":"bogus"}""")) {
            stored.writeText(damaged)
            val turn = WorkspaceRoutes(UserWorkspace(root)).personalize(identity, request).parameters
            check(turn.thinkingEffort == "low" && turn.approvalMode == "ask") { "damaged profile $damaged: ${turn.thinkingEffort}/${turn.approvalMode}" }
        }
        println("Thinking effort fallback passed: legacy profile, explicit request effort and stored preference")
    } finally { root.deleteRecursively() }
}
