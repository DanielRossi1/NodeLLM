package nodellm.core

/** [SHORT] turns get a smaller reasoning ceiling, no per-turn tail and no tool calls; everything else keeps the effort's full ceiling. */
enum class TurnWeight { SHORT, STANDARD }

/**
 * Size class of the latest user turn. SHORT is small talk only: every word belongs to [ShortTurnLexicon], the turn is at most
 * [ShortTurnLexicon.MAX_WORDS] words, on one line and without a question mark. Any other word (a verb, a request, a name, a
 * number) makes the turn STANDARD however short: "Rifai la rinomina." is work, and "Dimostra che √2 è irrazionale" needs full reasoning.
 * An acknowledgement after a reply that asks or offers an action ("Vuoi che elimini il file?") is a go-ahead, so it is STANDARD.
 * The tools offered do not change the class; a SHORT turn bans and refuses tool calls ([callsBlocked]).
 */
object TurnComplexity {
    /** One turn's class. [afterProposal] is true when the reply before it asks or offers an action (see [proposes]). */
    fun of(latestUserText: String, afterProposal: Boolean = false): TurnWeight {
        val text = latestUserText.trim()
        val small = text.isNotEmpty() && '?' !in text && '\n' !in text && ShortTurnLexicon.covers(text)
        return if (small && !(afterProposal && ShortTurnLexicon.affirms(text))) TurnWeight.SHORT else TurnWeight.STANDARD
    }

    private val OFFER_CUES = listOf(" vuoi ", " posso ", " procedo ", " devo ", " would you ", " shall i ", " should i ", " want me to ",
        " do you want ", " quieres ", " puedo ", " voulez ", " puis je ", " mochtest ", " soll ich ", " queres ")

    /** The reply asks a question or offers an action: it ends with a question mark, or its last line carries an offer phrase. */
    fun proposes(reply: String?): Boolean {
        val text = reply?.trimEnd { !it.isLetterOrDigit() && it != '?' } ?: return false
        if (text.endsWith('?')) return true
        val lastLine = " ${ShortTurnLexicon.words(text.substringAfterLast('\n')).joinToString(" ")} "
        return OFFER_CUES.any { it in lastLine }
    }

    /**
     * Tools that every default master chat offers without a toggle: the node skills reader, the skill saver (the node
     * policy asks the master before each save, and it runs only when the user asks for a procedure) and the question tool.
     * The app sends them with every turn. They do not decide the class of a turn, which is set by its text alone; any other
     * tool is "work" and is reported by [offersWork] for the prefix signature only.
     */
    val ALWAYS_OFFERED = setOf("skills.read", "skills.create", "user.ask")

    fun offersWork(tools: List<ModelTool>): Boolean = tools.any { it.name !in ALWAYS_OFFERED }

    /** The latest turn is the client's reply when one is supplied, otherwise the last user message of the history; null when neither exists. */
    fun weigh(messages: List<ChatMessage>, parameters: GenerationParameters): TurnWeight {
        parameters.turnWeight?.let { return it }
        val latest = parameters.latestUserReply.ifBlank { messages.lastOrNull { it.role == "user" }?.content } ?: return TurnWeight.STANDARD
        return of(latest, afterProposal = proposes(priorReply(messages, parameters)))
    }

    /** The assistant reply before the latest turn: the last reply before the last user message, or the last reply when the turn is the client's. */
    private fun priorReply(messages: List<ChatMessage>, parameters: GenerationParameters): String? {
        val history = if (parameters.latestUserReply.isNotBlank()) messages else messages.subList(0, messages.indexOfLast { it.role == "user" }.coerceAtLeast(0))
        return history.lastOrNull { it.role == "assistant" }?.content
    }

    /**
     * A SHORT turn with tools on offer may not open a tool call: a greeting must not run skills.read, a data tool or
     * chat.search. Regression (25 November, phone): "ok" with work tools offered was never SHORT, so the block never
     * applied and the model opened Create skill and Read guide.
     */
    fun blocksToolCalls(weight: TurnWeight, toolsOffered: Boolean): Boolean = weight == TurnWeight.SHORT && toolsOffered

    /** The one decision of whether this turn bans tool calls: the native prompt bans their openings and the gateway refuses any call parsed from it. */
    fun callsBlocked(messages: List<ChatMessage>, parameters: GenerationParameters): Boolean = blocksToolCalls(weigh(messages, parameters), parameters.tools.isNotEmpty())

    /**
     * The model's reasoning switch for one turn. A SHORT turn answers directly unless the effort is explicitly high;
     * effort low never reasons. The switch changes only the generation prompt, after the stable system prefix.
     */
    fun thinkingEnabled(effort: String, weight: TurnWeight): Boolean = effort != "low" && (weight == TurnWeight.STANDARD || effort == "high")

    /** The reasoning switch the native prompt renders for this request: the same decision NativePrompt makes for the turn. */
    fun thinkingFor(messages: List<ChatMessage>, parameters: GenerationParameters): Boolean = thinkingEnabled(parameters.thinkingEffort, weigh(messages, parameters))
}
