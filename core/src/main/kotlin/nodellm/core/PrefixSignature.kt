package nodellm.core

/**
 * The inputs of the master's stable system prompt from its last request: what a warm-up needs to rebuild the same prefix
 * after a model load. Per-turn text (the latest user turn, client instructions) is deliberately absent.
 */
data class PrefixSignature(
    val owner: String, val thinkingEffort: String, val personalInstructions: String, val skillContext: String,
    val tools: List<ModelTool>, val promptTokens: Int, val prefillMillis: Int
) {
    init { require(owner.isNotEmpty() && promptTokens >= 0 && prefillMillis >= 0) }

    fun encode(): String = FieldCodec.encode(listOf(VERSION, owner, thinkingEffort, personalInstructions, skillContext,
        FieldCodec.encode(tools.map { encodeTool(it) }), promptTokens.toString(), prefillMillis.toString()))

    /** The generation parameters a warm-up sends: exactly the inputs of the system message, and no per-turn text. */
    fun warmUpParameters(): GenerationParameters = GenerationParameters(maximumTokens = 1, thinkingEffort = thinkingEffort,
        personalInstructions = personalInstructions, skillContext = skillContext, tools = tools, cacheOwner = owner, prefillOnly = true)

    companion object {
        private const val VERSION = "prefix-signature-2"
        /** Kind of a plain chat turn (no work tool offered); other kinds are named by their tool set. */
        const val CHAT = "chat"

        /**
         * The kind of a turn's tool set: a plain chat, or a digest of the work tool names. Signatures and snapshots are kept
         * per kind, so a Work run before a restart cannot replace the chat prefix that the first chat turn needs.
         */
        fun kindOf(tools: List<ModelTool>): String = if (!TurnComplexity.offersWork(tools)) CHAT
            else "tools-" + java.security.MessageDigest.getInstance("SHA-256")
                .digest(tools.map { it.name }.sorted().joinToString("\n").toByteArray()).take(6).joinToString("") { "%02x".format(it) }

        /** The signature of a turn that decoded its prompt: the same inputs the warm-up replays. */
        fun of(parameters: GenerationParameters, promptTokens: Int, prefillMillis: Int): PrefixSignature =
            PrefixSignature(parameters.cacheOwner, parameters.thinkingEffort, parameters.personalInstructions,
                parameters.skillContext, parameters.tools, promptTokens, prefillMillis)

        fun decode(text: String): PrefixSignature {
            val f = FieldCodec.decode(text)
            require(f.size == 8 && f[0] == VERSION) { "Unknown prefix signature" }
            return PrefixSignature(f[1], f[2], f[3], f[4], FieldCodec.decode(f[5]).map { decodeTool(it) },
                f[6].toInt(), f[7].toInt())
        }

        private fun encodeTool(tool: ModelTool): String = FieldCodec.encode(listOf(tool.name, tool.description,
            tool.argument, tool.argumentDescription, FieldCodec.encode(tool.more.flatMap { listOf(it.first, it.second) }),
            FieldCodec.encode(tool.optional.sorted()), FieldCodec.encode(ArgumentTypeCodec.encode(tool.types))))

        private fun decodeTool(text: String): ModelTool {
            val f = FieldCodec.decode(text)
            require(f.size == 7) { "Malformed tool in prefix signature" }
            val more = FieldCodec.decode(f[4]).chunked(2).map { it[0] to it[1] }
            return ModelTool(f[0], f[1], f[2], f[3], more, FieldCodec.decode(f[5]).toSet(), ArgumentTypeCodec.decode(FieldCodec.decode(f[6])))
        }
    }
}
