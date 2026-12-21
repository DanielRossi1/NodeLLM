package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.*

/**
 * A synthesized signature (warm-up after a clean install) must equal the signature of the first real default chat turn,
 * tools included. The real side runs the admitted run through ConversationParameters.prepare, as the engine does.
 */
fun main() {
    val all = setOf(BuiltinSkills.NAME, UserQuestion.NAME, MathTool.NAME, ModelSkills.CREATE)
    check(DefaultChatTools.names(all) == listOf(BuiltinSkills.NAME, UserQuestion.NAME, MathTool.NAME)) { "skills.create is not a default tool; math.calc is" }
    check(DefaultChatTools.names(all, skillSaveEnabled = true) == listOf(BuiltinSkills.NAME, UserQuestion.NAME, MathTool.NAME, ModelSkills.CREATE)) { "composer order, then skills.create when allowed" }
    check(DefaultChatTools.names(setOf(BuiltinSkills.NAME, UserQuestion.NAME)) == listOf(BuiltinSkills.NAME, UserQuestion.NAME)) { "math.calc is listed only when the node offers it" }
    check(DefaultChatTools.offersDefaults(listOf(BuiltinSkills.NAME)) && DefaultChatTools.offersDefaults(listOf("code.run", UserQuestion.NAME)) &&
        !DefaultChatTools.offersDefaults(listOf("code.run", "web.search"))) { "a chat with the composer's default tools gets math.calc; a Work-only chat is not a default" }
    check(DefaultChatTools.names(setOf(BuiltinSkills.NAME, UserQuestion.NAME), skillSaveEnabled = true) == listOf(BuiltinSkills.NAME, UserQuestion.NAME)) { "create is listed only when available" }
    check(DefaultChatTools.names(setOf(UserQuestion.NAME, ModelSkills.CREATE), skillSaveEnabled = true) == listOf(UserQuestion.NAME)) { "create needs the skill reader" }
    check(DefaultChatTools.names(emptySet()).isEmpty()) { "nothing available, nothing offered" }

    val identity = Identity("master", "native", Role.MASTER, setOf("inference:submit", "jobs:read", "jobs:cancel"))
    val schemas = mapOf(BuiltinSkills.NAME to BuiltinSkills.schema, UserQuestion.NAME to UserQuestion.schema, MathTool.NAME to MathTool.schema,
        ModelSkills.CREATE to ModelTool(ModelSkills.CREATE, "Save a skill.", "name", "Skill id."))
    val tools = DefaultChatTools.names(all).map { schemas.getValue(it) }
    check(ModelSkills.CREATE !in tools.map { it.name }) { "the default turn does not offer skills.create" }
    val skills = "Skill A: greet"
    val profile = JsonObject()
    val owner = PromptCacheOwner.of(identity)
    val synthesized = PersonalTurn.defaultChat(profile, owner, skills, tools, ToolProtocols.MINICPM_XML)

    val request = GenerationRequest(listOf(ChatMessage("user", "Ciao")), "model", PersonalTurn.apply(profile, GenerationParameters(), skills).copy(cacheOwner = owner))
    val run = ConversationRun(identity, request, tools, 8, 5000, protocol = ToolProtocols.MINICPM_XML)
    val real = ConversationParameters.prepare(run, 512)

    check(PrefixSignature.of(synthesized, 1331, PrefixRate(1024, 26_000)).encode() == PrefixSignature.of(real, 1331, PrefixRate(1024, 26_000)).encode()) {
        "synthesized signature must equal the first real default turn's signature"
    }
    check(synthesized.tools.map { it.name } == DefaultChatTools.names(all)) { "the synthesized turn offers the default tools" }
    check(DefaultChatTools.skillSaveEnabled(listOf(mapOf("id" to ModelSkills.CREATE, "policy" to "ALLOW"))) &&
        !DefaultChatTools.skillSaveEnabled(listOf(mapOf("id" to ModelSkills.CREATE, "policy" to "ASK")))) { "only ALLOW enables skills.create by default" }
    check(PrefixSignature.of(PersonalTurn.defaultChat(profile, owner, skills, emptyList(), ToolProtocols.MINICPM_XML), 1331, PrefixRate(1024, 26_000)).encode()
        != PrefixSignature.of(real, 1331, PrefixRate(1024, 26_000)).encode()) { "a signature without tools is a different prefix" }
    // Regression: with no guide to read, skills.read invited a made-up name ("writing/story", "Available skills: none") and burned turns.
    val offered = listOf(BuiltinSkills.NAME, UserQuestion.NAME, MathTool.NAME, "mcp.call")
    check(DefaultChatTools.withoutEmptyGuideIndex(offered, emptySet()) == listOf(UserQuestion.NAME, MathTool.NAME, "mcp.call")) { "no guides: the readers are not offered" }
    check(DefaultChatTools.withoutEmptyGuideIndex(offered, setOf("a")) == offered && DefaultChatTools.withoutEmptyGuideIndex(offered, null) == offered) { "guides or no restriction: unchanged" }
    println("Default chat checks passed: the synthesized signature equals the first real default turn's, tools included")
}
