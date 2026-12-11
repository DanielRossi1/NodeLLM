package nodellm.android

import java.time.ZonedDateTime
import nodellm.core.*
import nodellm.gateway.ToolCallInstructions

/**
 * One immutable rendering snapshot shared by token counting and actual generation. [now] is the node's local clock: the run's
 * clock when the parameters carry one, so every step of a run renders the same date and time.
 * The system message depends only on the master settings, the offered tools and the date; per-turn guidance and notes are a tail of the latest user turn.
 */
internal class NativePrompt(systemPrompt: String, parameters: GenerationParameters, private val fixedSystem: Boolean = false,
                            private val protocol: String? = ToolProtocols.MINICPM_XML, private val now: ZonedDateTime = parameters.nodeClock ?: ZonedDateTime.now(),
                            turnMessages: List<ChatMessage> = emptyList(), harnessPrompt: String = NodeInstructions.HARNESS) {
    /** Size class of the latest turn; it drives the reasoning switch and the reasoning ceiling. */
    val weight: TurnWeight = TurnComplexity.weigh(turnMessages, parameters)
    /** The reasoning switch of this turn; it is outside the system message, so the stable prefix is the same either way. */
    val thinking = TurnComplexity.thinkingEnabled(parameters.thinkingEffort, weight)
    /** Why this turn bans tool calls: "tools closed" for a closed step, "short turn" for a SHORT turn with tools offered; null allows them. */
    val callBanReason: String? = when {
        parameters.callsBlocked -> "tools closed"
        TurnComplexity.blocksToolCalls(weight, parameters.tools.isNotEmpty()) -> "short turn"
        else -> null
    }
    /** The call openings this turn bans at sampling, newline-separated; null keeps tool calls allowed or the protocol has no opening. */
    val toolCallOpening: String? = if (callBanReason != null) ToolProtocols.callOpenings(protocol).takeIf { it.isNotEmpty() }?.joinToString("\n") else null
    /** One diagnostic line per generation: weight, reasoning switch, effort and offered tool names. Never the user's text. */
    val diagnostic = "turn=$weight thinking=$thinking effort=${parameters.thinkingEffort} tools=${parameters.tools.joinToString(",") { it.name }}"
    // The generic protocol describes tools in the node's own text: unknown templates do not render a tools list.
    val tools = NativeToolSchema.json(if (protocol == ToolProtocols.GENERIC) emptyList() else parameters.tools)
    private val system: ByteArray
    private val clientInstructions = PromptSpans.strip(parameters.clientInstructions)
    private val userReply = PromptSpans.strip(parameters.latestUserReply)
    private val turnNotes = PromptSpans.strip(parameters.turnNotes)
    private val visualFormat = parameters.visualOutputFormat
    private val effort = parameters.thinkingEffort
    private val codeTools = parameters.tools.any { it.name in ToolCallInstructions.EXECUTORS }
    init {
        // Personal instructions, skills and the visual format carry user- or model-authored text: they are untrusted spans.
        val guidance = DeliberationGuidance.stable(parameters.tools.any { it.name == "user.ask" })
        val context = if (visualFormat == VisualOutputFormat.NONE) listOf(guidance,ResponseFormatting.CONTEXT,PromptSpans.untrusted(parameters.skillContext))
            else listOf(visualFormat.instruction)
        val preset = PromptSpans.strip(systemPrompt)
        val harness = PromptSpans.strip(harnessPrompt)
        val parts = listOf(harness).filter { it.isNotBlank() } + (if (preset.isBlank() || preset == NodeInstructions.DEFAULT) emptyList() else listOf(preset))
        system = (parts + listOf(NowContext.systemLine(now), ActionGuidance.TEXT, PromptSpans.untrusted(parameters.personalInstructions)) + context)
            .filter { it.isNotBlank() }.joinToString("\n\n").toByteArray()
    }
    /** The messages as the prompt renders them (generic tool turns merged, the pending reply appended). */
    private fun rendered(original: List<ChatMessage>): List<ChatMessage> {
        // The failed draft remains in the run transcript, but must not anchor this one correction to its invented data.
        val grounded = if (visualFormat != VisualOutputFormat.NONE && original.lastOrNull()?.role == "assistant") original.dropLast(1) else original
        val history = if (protocol == ToolProtocols.GENERIC) ToolCallInstructions.genericMessages(grounded) else grounded
        val messages = history + if (userReply.isEmpty()) emptyList() else listOf(ChatMessage("user", userReply))
        // The native reader counts the system message too; both limits come from one constant.
        if (messages.size + 1 > PromptMessageLimit.NATIVE) throw PromptPreparationRejected("The conversation has too many messages for one prompt. Start a new chat or enable rolling context.")
        return messages
    }
    /** Prepared images of [original] in the order of the markers [encode] writes (user turns only, earlier turns first). */
    fun images(original: List<ChatMessage>): List<ImageInput> = rendered(original).flatMap { it.images }
    fun encode(original: List<ChatMessage>): Pair<Array<ByteArray>,Array<ByteArray>> {
        val messages = rendered(original)
        // Text never carries the image marker itself: with images in the prompt it is removed from every text, system included.
        val hasImages = messages.any { it.images.isNotEmpty() }
        fun clean(text: String) = if (hasImages) ImageMarker.strip(text) else text
        val lastUser = messages.indexOfLast { it.role == "user" }
        val contents = messages.mapIndexed { index,message ->
            val body = if (index == lastUser && clientInstructions.isNotBlank())
                "Client instructions for this request:\n$clientInstructions\n\nUser request:\n${clean(message.content)}" else clean(message.content)
            // Only the latest user turn carries the per-turn tail. Earlier turns render without it, so no tail is repeated in history.
            val tail = if (index == lastUser) currentTail(message.content, TurnComplexity.proposes(messages.take(index).lastOrNull { it.role == "assistant" }?.content)) else null
            // Per-turn notes stay out of the system message: they change between turns, the system prefix must not.
            val notes = if (index == lastUser) turnNotes.takeIf { it.isNotBlank() } else null
            PromptSpans.strip(ImageMarker.prefix(message.images.size) + clean(listOfNotNull(body, notes, tail).joinToString("\n\n"))).toByteArray()
        }
        // Templates with a fixed system prompt render it themselves and reject any other system message.
        if (fixedSystem) return messages.map { it.role.toByteArray() }.toTypedArray() to contents.toTypedArray()
        return (listOf("system")+messages.map { it.role }).map { it.toByteArray() }.toTypedArray() to (listOf(clean(system.decodeToString()).toByteArray())+contents).toTypedArray()
    }
    /** The latest turn's tail is decided from its own text and the reply before it, the same rule as [TurnComplexity.weigh]. */
    private fun currentTail(text: String, afterProposal: Boolean): String? = when (TurnComplexity.of(text, afterProposal)) {
        TurnWeight.SHORT -> TurnTail.shortTail(now, text)
        TurnWeight.STANDARD -> TurnTail.render(now, effort, TurnTail.drawingHint(text, visualFormat), codeTools)
    }
}
