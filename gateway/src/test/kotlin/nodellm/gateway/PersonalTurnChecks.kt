package nodellm.gateway

import com.google.gson.JsonObject
import java.io.File
import nodellm.core.*

/**
 * Regression: a warm-up synthesized from the master's current settings must produce the same signature as the first real
 * master turn with the default composer (no tools, thinking "auto"), so the very first chat after a load hits the snapshot.
 */
fun main() {
    val root = File("build/prefix-warmup/personal-turn-checks").apply { deleteRecursively(); mkdirs() }
    val storage = UserWorkspace(root)
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    storage.updateProfile(master.userId, JsonObject().apply { addProperty("thinkingEffort", "high"); addProperty("instructions", "Be brief.") })
    val skills: (Identity) -> String = { "Skill: greet" }

    val tools = DefaultChatTools.names(setOf(BuiltinSkills.NAME, UserQuestion.NAME)).map { if (it == BuiltinSkills.NAME) BuiltinSkills.schema else UserQuestion.schema }
    val turn = GenerationRequest(listOf(ChatMessage("user", "Ciao")), null, GenerationParameters(thinkingEffort = "auto", tools = tools))
    val personal = WorkspaceRoutes(storage, { id, _ -> skills(id) }).personalize(master, turn).parameters
    val real = ToolCallInstructions.apply(personal, ToolProtocols.MINICPM_XML).copy(cacheOwner = PromptCacheOwner.of(master))
    val synthesized = PersonalTurn.defaultMaster(storage, master, skills, tools, ToolProtocols.MINICPM_XML)

    check(real.thinkingEffort == "high" && real.personalInstructions.contains("Be brief.")) { "the profile reaches the real turn" }
    check(real.tools.map { it.name } == listOf(BuiltinSkills.NAME, UserQuestion.NAME) && real.cacheOwner.isNotEmpty()) { "default composer tools, keyed by the master" }
    check(synthesized == real) { "synthesized default turn equals the real default turn" }
    check(PrefixSignature.of(synthesized, 1331, PrefixRate(1024, 26_000)) == PrefixSignature.of(real, 1331, PrefixRate(1024, 26_000))) { "same signature" }
    check(PersonalTurn.defaultMaster(storage, master, { "Other skill" }, tools, ToolProtocols.MINICPM_XML).skillContext.startsWith("Other skill")) { "skills are read at synthesis time" }
    println("Personal turn checks passed: synthesized default master turn equals the first real turn's parameters")
}
