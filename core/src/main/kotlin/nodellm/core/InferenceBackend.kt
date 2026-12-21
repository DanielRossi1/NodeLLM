package nodellm.core

import java.time.ZonedDateTime

data class ModelCapabilities(
    val id: String,
    val text: Boolean,
    val images: Boolean = false,
    val video: Boolean = false,
    val tools: Boolean = false,
    val toolProtocol: String? = null,
    val descriptor: ModelDescriptor? = null,
    val defaultGeneration: SamplingSettings? = null, val contextSize: Int? = null, val prefilledReasoning: Boolean = false, val prefilledReasoningLow: Boolean = false,
    /** The model's own template rejects any system message but its built-in one (detected by rendering, never by name). */
    val fixedSystemPrompt: Boolean = false, val kvCache: KvCacheMode = KvCacheMode.F16,
    /** How [toolProtocol] was chosen and which tool format the template names; null for runtimes without a template. */
    val toolDetection: ToolProtocolDetection? = null,
    /** The chat template mentions reasoning markers (enable_thinking or think tags). */
    val thinkingSupported: Boolean = false
)

data class GenerationParameters(
    val maximumTokens: Int = 512,
    val temperature: Double = 0.7,
    val topP: Double = 0.9,
    val thinkingEffort: String = "auto",
    val personalInstructions: String = "",
    val tools: List<ModelTool> = emptyList(),
    val approvalMode: String = "ask",
    val skillContext: String = "",
    val topK: Int = 0, val minP: Double = 0.0, val repeatPenalty: Double = 1.0, val repeatLastN: Int = 64, val seed: Long? = null,
    val presencePenalty: Double = 0.0, val frequencyPenalty: Double = 0.0, val dryMultiplier: Double = 0.0, val dryBase: Double = 1.75,
    val dryAllowedLength: Int = 2, val dryPenaltyLastN: Int = -1, val sequenceBreakers: List<String> = SamplingSettings.DEFAULT_SEQUENCE_BREAKERS,
    val rollingContext: Boolean = false, val clientInstructions: String = "",
    /** Set by the job engine from the caller's identity, never by a client: lets the runtime keep that user's KV prefix. */
    val cacheOwner: String = "",
    /** Only a live owner-authenticated user.ask answer; request JSON and archived tool text cannot set this. */
    val latestUserReply: String = "",
    /** A user.ask question was already asked in this run: the decision text then invites no further question in reply. */
    val questionAsked: Boolean = false,
    /** Size class fixed by a Work run at its first step: injected run messages never change it. Null: decided by the messages. */
    val turnWeight: TurnWeight? = null,
    /** Internal, live format-correction job only; not a profile, API option or model-supplied grammar. */
    val visualOutputFormat: VisualOutputFormat = VisualOutputFormat.NONE,
    /** Client-requested JSON grammar body (`answer` root, see gateway JsonGrammar); empty = unconstrained. Applies after reasoning. */
    val structuredGrammar: String = "",
    /** Which contract [structuredGrammar] serves; set exactly when a grammar is attached (see [StructuredGrammarKind]). */
    val structuredGrammarKind: StructuredGrammarKind? = null,
    /** Output tokens kept free after reasoning so a tool call can complete; 0 outside tool-enabled Work steps. */
    val reasoningReserve: Int = 0,
    /** Position in a Work run, which caps this step's reasoning (see [ReasoningStage]); chat and first steps keep the effort cap. */
    val reasoningStage: ReasoningStage = ReasoningStage.FIRST,
    /** Warm-up only: decode the stable system prefix, save it in the prefix cache, then stop without sampling. */
    val prefillOnly: Boolean = false,
    /** Warm-up chunk only: the prefix ends at this many tokens, saved there (0: the whole stable prefix). See PrefixWarmupSchedule. */
    val prefillUntil: Int = 0,
    /** Node clock of the conversation run, fixed at its start so every step renders the same date and time; null uses the render time. */
    val nodeClock: ZonedDateTime? = null,
    /** Tool calls are closed for this step although the run offered tools: the sampler bans every call opening (native side). */
    val callsBlocked: Boolean = false,
    /** Per-turn notes (Work file list, project notes, step facts): rendered in the latest user turn, never in the system message, so the system prefix stays byte-stable. */
    val turnNotes: String = "",
    /** Enabled built-in tools named by the stable prompt when mcp.call is offered; set per step from the switches, never by a client. */
    val builtinTools: List<BuiltinToolHint> = emptyList(),
    /** Enabled external MCP server names, master order; named in the system message only while mcp.tools and mcp.call are offered (see [ExternalServerNotice]). */
    val externalServers: List<String> = emptyList(),
    /** Internal self-test only: the prompt carries no system message, and no per-turn tail, so a probe decodes its own few tokens and not the node's instructions. */
    val bareSystem: Boolean = false
) {
    val sampling get() = SamplingSettings(maximumTokens,temperature,topP,topK,minP,repeatPenalty,repeatLastN,seed,
        presencePenalty,frequencyPenalty,dryMultiplier,dryBase,dryAllowedLength,dryPenaltyLastN,sequenceBreakers)
    init {
        sampling
        require(thinkingEffort in setOf("auto", "low", "medium", "high") && personalInstructions.length <= 6000)
        require(maximumTokens > 0)
        require(prefillUntil >= 0 && (prefillUntil == 0 || prefillOnly))
        require(temperature.isFinite() && temperature in 0.0..2.0)
        require(topP.isFinite() && topP > 0 && topP <= 1)
        require(tools.size <= MAXIMUM_TOOLS_PER_REQUEST && tools.map { it.name }.distinct().size == tools.size)
        require(builtinTools.size <= BuiltinToolHint.MAXIMUM && builtinTools.map { it.name }.distinct().size == builtinTools.size)
        require(approvalMode in setOf("ask", "auto_read", "auto_allowed") && skillContext.length <= 16_384)
        require(clientInstructions.length <= 32000 && '\u0000' !in clientInstructions)
        require(cacheOwner.length <= 128)
        require(latestUserReply.length <= 2000 && '\u0000' !in latestUserReply)
        require(structuredGrammar.length <= 65_536 && '\u0000' !in structuredGrammar)
        require(structuredGrammar.isEmpty() || visualOutputFormat == VisualOutputFormat.NONE)
        require((structuredGrammar.isEmpty()) == (structuredGrammarKind == null))
        require(reasoningReserve in 0..maximumTokens)
        require(turnNotes.length <= 32_000 && '\u0000' !in turnNotes)
    }
}

data class ChatMessage(val role: String, val content: String, val toolCallId: String? = null, val name: String? = null,
                       /** Prepared images of a user turn, in marker order; they travel with their turn through context selection. */
                       val images: List<ImageInput> = emptyList()) {
    init {
        require(images.isEmpty() || (role == "user" && images.size <= ImageMarker.MAXIMUM_PER_MESSAGE)) { "Images belong to user messages, at most ${ImageMarker.MAXIMUM_PER_MESSAGE} per message" }
        require(role in setOf("user", "assistant", "tool") && '\u0000' !in content)
        require(if (role == "tool") !toolCallId.isNullOrBlank() && !name.isNullOrBlank() else toolCallId == null && name == null)
    }
}

/**
 * Thrown by a backend whose generation was stopped by the node owner's model load or unload (not by the request's own cancel):
 * the engine reports it to the client as a retryable preemption, like a master job taking the slot.
 */
class GenerationPreempted(message: String = "The model is being changed by the node owner.") : IllegalStateException(message)

interface InferenceBackend : AutoCloseable {
    val models: List<ModelCapabilities>
    fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                 cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome
    /** Client requests this runtime decodes together (docs/continuous-batching.md); 1 runs one job at a time. */
    val parallelSlots: Int get() = 1
    /** [generate] in the master lane ([master]) or a client lane; called concurrently only when [parallelSlots] > 1. */
    fun generateInLane(master: Boolean, model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                       cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome = generate(model, messages, parameters, cancelled, onText)
    /** Token ids of raw client text, without special-token parsing. Runtimes without a tokenizer refuse. */
    fun tokenize(model: String, text: String, addSpecial: Boolean): IntArray = tokenizerUnavailable()
    /** Text of token ids with control tokens rendered as nothing. Runtimes without a tokenizer refuse. */
    fun detokenize(model: String, tokens: IntArray): String = tokenizerUnavailable()
    /** Token ids of the prompt exactly as [generate] would render these messages and parameters (no rolling trim). */
    fun promptTokens(model: String, messages: List<ChatMessage>, parameters: GenerationParameters): IntArray = tokenizerUnavailable()
}

private fun tokenizerUnavailable(): Nothing = throw UnsupportedOperationException("Tokenization is unavailable on this runtime.")

/**
 * Ordinals match the native engine codes. REPETITION: stopped because the answer repeated the same lines.
 * LOW_MEMORY: the KV cache could not grow without risking the low-memory killer (native/kv-growth-guard.hpp); the text so far is kept.
 */
enum class FinishReason { STOP, LENGTH, CANCELLED, REPETITION, LOW_MEMORY }
/** [promptFallback]: the native renderer neutralized control markers of user or tool text (diagnostic, see native). */
data class GenerationOutcome(val reason: FinishReason, val promptTokens: Int? = null,
                             val completionTokens: Int? = null, val contextWindow: ContextWindow? = null,
                             val promptFallback: Boolean = false, val timings: GenerationTimings? = null) {
    init { require(promptTokens == null || promptTokens >= 0); require(completionTokens == null || completionTokens >= 0) }
}
