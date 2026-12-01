package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.*

/**
 * The master's personal settings applied to one turn. Real requests and the prefix warm-up both use [apply], so the
 * system prefix a warm-up replays is the one a first chat turn with the same settings would render.
 */
object PersonalTurn {
    fun apply(profile: JsonObject, parameters: GenerationParameters, skillContext: String): GenerationParameters = parameters.copy(
        thinkingEffort = parameters.thinkingEffort.takeUnless { it == "auto" } ?: PersonalProfile.effort(profile),
        personalInstructions = PersonalProfile.instructions(profile),
        approvalMode = PersonalProfile.stored(profile, "approvalMode") ?: "ask", skillContext = skillContext)

    /** The parameters of a plain master chat turn before any message: the given tools, personal settings and tool-call instructions. */
    fun defaultChat(profile: JsonObject, owner: String, skills: String, tools: List<ModelTool>, protocol: String?): GenerationParameters =
        ToolCallInstructions.apply(apply(profile, GenerationParameters(tools = tools), skills).copy(cacheOwner = owner),
            protocol ?: ToolProtocols.MINICPM_XML)

    /**
     * Stand-in for the first default master chat turn, used by the warm-up before any master turn has been saved. [tools] are
     * the schemas [DefaultChatTools.offered] gives for this node, so the signature equals the real turn's.
     */
    fun defaultMaster(storage: UserWorkspace, identity: Identity, skills: (Identity) -> String, tools: List<ModelTool>, protocol: String?): GenerationParameters =
        defaultChat(storage.profile(identity.userId), PromptCacheOwner.of(identity), skills(identity), tools, protocol)
}
