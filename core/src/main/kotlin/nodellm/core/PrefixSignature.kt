package nodellm.core

/**
 * The inputs of the master's stable system prompt from its last request: what a warm-up needs to rebuild the same prefix
 * after a model load. Per-turn text (the latest user turn, client instructions) is deliberately absent. [rate] is the prefill
 * speed measured on decoded tokens only (see [PrefixRate.measure]).
 */
data class PrefixSignature(
    val owner: String, val thinkingEffort: String, val personalInstructions: String, val skillContext: String,
    val tools: List<ModelTool>, val promptTokens: Int, val rate: PrefixRate, val builtinTools: List<BuiltinToolHint> = emptyList(),
    /** Names of the enabled external MCP servers that the system line names (see [ExternalServerNotice]). */
    val externalServers: List<String> = emptyList()
) {
    init { require(owner.isNotEmpty() && promptTokens >= 0) }

    fun encode(): String = FieldCodec.encode(listOf(VERSION, owner, thinkingEffort, personalInstructions, skillContext,
        FieldCodec.encode(tools.map { encodeTool(it) }), FieldCodec.encode(builtinTools.map { encodeBuiltin(it) }),
        FieldCodec.encode(externalServers), promptTokens.toString(), rate.tokens.toString(), rate.millis.toString()))

    /** The generation parameters a warm-up sends: exactly the inputs of the system message, and no per-turn text. */
    fun warmUpParameters(prefillUntil: Int = 0): GenerationParameters = GenerationParameters(maximumTokens = 1, thinkingEffort = thinkingEffort,
        personalInstructions = personalInstructions, skillContext = skillContext, tools = tools, cacheOwner = owner, prefillOnly = true,
        prefillUntil = prefillUntil, builtinTools = builtinTools, externalServers = externalServers)

    companion object {
        /** Version 7: the system line names the external MCP servers, so every version 6 snapshot is ignored. Version 6 made the calculator a default tool; version 5 added the built-in tools field. */
        private const val VERSION = "prefix-signature-7"
        /** Kind of a plain chat turn: exactly these tools, the set [DefaultChatTools] offers without a toggle (the gateway checks equality). */
        const val CHAT = "chat"
        val CHAT_TOOLS: Set<String> = setOf("skills.read", "user.ask", "math.calc")

        /**
         * The kind of a turn's tool set: the plain chat set, or a digest of every other set of names and built-in tools. The stable prompt
         * names the offered tools and the enabled built-in ones, so each set has its own prefix and its own snapshot; a set that differs by
         * one tool, or by one switched built-in tool, never reuses another's.
         */
        fun kindOf(tools: List<ModelTool>, builtinTools: List<BuiltinToolHint> = emptyList(), externalServers: List<String> = emptyList()): String =
            if (builtinTools.isEmpty() && externalServers.isEmpty() && tools.map { it.name }.toSet() == CHAT_TOOLS) CHAT
            else "tools-" + java.security.MessageDigest.getInstance("SHA-256")
                .digest((tools.map { it.name }.distinct().sorted().joinToString("\n") + builtinTools.joinToString("") { "\n+" + encodeBuiltin(it) } +
                    externalServers.joinToString("") { "\n@" + FieldCodec.encode(listOf(it)) })
                    .toByteArray()).take(6).joinToString("") { "%02x".format(it) }

        /** The signature of a turn that decoded its prompt: the same inputs the warm-up replays. */
        fun of(parameters: GenerationParameters, promptTokens: Int, rate: PrefixRate = PrefixRate.NONE): PrefixSignature =
            PrefixSignature(parameters.cacheOwner, parameters.thinkingEffort, parameters.personalInstructions,
                parameters.skillContext, parameters.tools, promptTokens, rate, parameters.builtinTools, parameters.externalServers)

        fun decode(text: String): PrefixSignature {
            val f = FieldCodec.decode(text)
            require(f.size == 11 && f[0] == VERSION) { "Unknown prefix signature" }
            return PrefixSignature(f[1], f[2], f[3], f[4], FieldCodec.decode(f[5]).map { decodeTool(it) },
                f[8].toInt(), PrefixRate(f[9].toInt(), f[10].toInt()), FieldCodec.decode(f[6]).map { decodeBuiltin(it) }, FieldCodec.decode(f[7]))
        }

        private fun encodeTool(tool: ModelTool): String = FieldCodec.encode(listOf(tool.name, tool.description,
            tool.argument, tool.argumentDescription, FieldCodec.encode(tool.more.flatMap { listOf(it.first, it.second) }),
            FieldCodec.encode(tool.optional.sorted()), FieldCodec.encode(ArgumentTypeCodec.encode(tool.types))))

        private fun encodeBuiltin(tool: BuiltinToolHint): String = FieldCodec.encode(listOf(tool.name, FieldCodec.encode(tool.arguments)))

        private fun decodeBuiltin(text: String): BuiltinToolHint {
            val f = FieldCodec.decode(text)
            require(f.size == 2) { "Malformed built-in tool in prefix signature" }
            return BuiltinToolHint(f[0], FieldCodec.decode(f[1]))
        }

        private fun decodeTool(text: String): ModelTool {
            val f = FieldCodec.decode(text)
            require(f.size == 7) { "Malformed tool in prefix signature" }
            val more = FieldCodec.decode(f[4]).chunked(2).map { it[0] to it[1] }
            return ModelTool(f[0], f[1], f[2], f[3], more, FieldCodec.decode(f[5]).toSet(), ArgumentTypeCodec.decode(FieldCodec.decode(f[6])))
        }
    }
}
