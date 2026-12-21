package nodellm.gateway

import nodellm.core.Decision
import nodellm.core.Identity
import nodellm.core.ModelCapabilities
import nodellm.core.ModelTool

/**
 * The tools a plain master chat offers without a toggle: the single server-side definition. The synthesized prefix
 * signature (PersonalTurn.defaultMaster) and the first real default turn both take their names from here. The composer
 * (web/tool-controls.js mode()) sends skills.read and user.ask. skills.create is not a default: ConversationRoutes adds it
 * when the turn asks to save a skill, or when the master set its policy to ALLOW ([skillSaveEnabled]).
 */
object DefaultChatTools {
    /** Offered in every chat, in composer order: the skill reader, the question tool, then the calculator (math.calc). */
    val ALWAYS: List<String> = listOf(BuiltinSkills.NAME, UserQuestion.NAME, MathTool.NAME)

    /** A chat whose composer sends the skill reader or the question tool is a default chat; the client list never names math.calc. */
    fun offersDefaults(requested: List<String>): Boolean = requested.any { it == BuiltinSkills.NAME || it == UserQuestion.NAME }

    /** Names of a default turn given the tools the policy makes available, in the order ConversationRoutes builds them. */
    fun names(available: Set<String>, skillSaveEnabled: Boolean = false): List<String> {
        val requested = ALWAYS.filter { it in available }
        return requested + listOfNotNull(ModelSkills.CREATE.takeIf { skillSaveEnabled && BuiltinSkills.NAME in requested && it in available })
    }

    /** True when the master policy allows skills.create without a prompt: only then is it part of every default turn. */
    fun skillSaveEnabled(definitions: List<Map<String, Any>>): Boolean =
        definitions.any { it["id"] == ModelSkills.CREATE && it["policy"] == Decision.ALLOW.name }

    /** Names of the guide readers: with no guide to read they only invite a made-up name (a 2B model asked for "writing/story" and wasted two turns). */
    private val GUIDE_READERS = setOf(BuiltinSkills.NAME, BuiltinSkills.RUN)

    /** [names] without the guide readers when [selected] (the turn's usable guides, see SkillRoutes.selection) is known to be empty; null means unrestricted. */
    fun withoutEmptyGuideIndex(names: List<String>, selected: Set<String>?): List<String> =
        if (selected != null && selected.isEmpty()) names.filterNot { it in GUIDE_READERS } else names

    /** The schemas of a default turn for this identity and model: none when the model cannot use tools. */
    fun offered(broker: ToolBroker, identity: Identity, model: ModelCapabilities?): List<ModelTool> {
        if (model?.tools != true) return emptyList()
        val definitions = broker.definitions(identity)
        val available = definitions.filter { it["available"] == true }.map { it["id"] as String }.toSet()
        return ModelToolCatalog.select(broker, identity, names(available, skillSaveEnabled(definitions)))
    }
}
