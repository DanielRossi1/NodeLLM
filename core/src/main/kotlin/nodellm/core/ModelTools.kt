package nodellm.core

/** Schemas supplied by the node, never by model output or retrieved documents. */
/** Tool schemas in one request; the native renderer enforces the same value (kMaximumTools in native/prompt-template.cpp). */
const val MAXIMUM_TOOLS_PER_REQUEST = 24

/**
 * A tool schema. Arguments are strings, optionally typed by [types] (default: text). [accepts] judges the values as given;
 * the gateway coerces spellings such as "yes" or "3" to the canonical text first, so a typed value is never guessed here.
 */
data class ModelTool(val name: String, val description: String, val argument: String, val argumentDescription: String,
                     val more: List<Pair<String, String>> = emptyList(), val optional: Set<String> = emptySet(),
                     val types: Map<String, ArgumentType> = emptyMap()) {
    /** String arguments: [argument] first, then [more]. */
    val arguments: List<Pair<String, String>> get() = listOf(argument to argumentDescription) + more
    /** The type of [key]; text when the schema names none. */
    fun typeOf(key: String): ArgumentType = types[key] ?: ArgumentType.Text
    fun accepts(values: Map<String,String>): Boolean = values.keys.all { key -> arguments.any { it.first==key } } &&
        values.keys.containsAll(arguments.map { it.first }.toSet()-optional) &&
        values.all { (key, value) -> typeOf(key).coerce(value) != null }
    init {
        require(name.matches(Regex("[a-z][a-z0-9_.]{0,63}")) && arguments.size <= 4 && arguments.map { it.first }.distinct().size == arguments.size)
        require(optional.all { key -> arguments.any { it.first==key } })
        require(arguments.all { it.first.matches(Regex("[a-z][a-z0-9_]{0,63}")) })
        require(types.keys.all { key -> arguments.any { it.first==key } }) { "Typed argument is not in the schema: $name" }
    }
}

data class ToolCall(val id: String, val name: String, val arguments: Map<String, String>)

object ToolProtocols {
    const val MINICPM_XML = "minicpm-xml-v1"
    /** Hermes style: <tool_call>{"name": NAME, "arguments": {...}}</tool_call>, one or more per turn (Qwen3, Granite-style templates). */
    const val HERMES_JSON = "hermes-json-v1"
    /** Qwen3.5 style: <tool_call><function=NAME><parameter=ARG>value</parameter></function></tool_call>. */
    const val QWEN_XML = "qwen-xml-v1"
    // Exact official templates pinned in native/template-tests/fixtures, each rendered identically by the native engine.
    private val templates = mapOf("7451a05cf1e28a79d97d7c0bc951028c0b1915119bf9046acd06a0e3d931f47c" to MINICPM_XML,
        "cc945752db555d60949b16989df4ccfeb52a313d6b4b5c5229dd786e2e9fcf1c" to MINICPM_XML,
        "a4aee8afcf2e0711942cf848899be66016f8d14a889ff9ede07bca099c28f715" to QWEN_XML)   // prism-ml/Ternary-Bonsai-2-2B
    /** Any other template: the node describes the tools itself and reads the same XML calls (may be less reliable). */
    const val GENERIC = "node-xml-v1"
    /** Opening of every node tool call (Hermes, Qwen XML, MiniCPM and the generic format). A SHORT turn may ban it at sampling time. */
    const val CALL_OPENING = "<tool_call>"
    /**
     * Every call opening the protocol's parser accepts. A SHORT turn bans them at sampling (one-token openings only) and the
     * gateway refuses any call of that turn, so the openings are the same list in both places. Empty when there are no tool calls.
     */
    fun callOpenings(protocol: String?): List<String> = when (protocol) {
        null -> emptyList()
        HERMES_JSON -> listOf(CALL_OPENING)
        MINICPM_XML -> listOf(CALL_OPENING, "<function=", "<function name=")
        else -> listOf(CALL_OPENING, "<function=")
    }
    /** Native protocol of a verified or recognised template, else the node's generic one; none when the model's system prompt is fixed. */
    fun forModel(source: ByteArray, fixedSystemPrompt: Boolean): String? = detect(source, fixedSystemPrompt).protocol
    /**
     * Pinned hashes are the trusted fast path. Other templates are classified by their markers (see
     * [ToolTemplateClassifier]); only an unambiguous Qwen XML or MiniCPM format selects the native parser.
     */
    fun detect(source: ByteArray, fixedSystemPrompt: Boolean): ToolProtocolDetection {
        val evidence = ToolTemplateClassifier.classify(String(source, Charsets.UTF_8))
        val pinned = forTemplate(source)
        if (pinned != null) return ToolProtocolDetection(pinned, ToolProtocolSource.VERIFIED_TEMPLATE, evidence.format, evidence.thinkingSupported,
            "Pinned template: tool format verified on the device.")
        val native = when (evidence.format) { ToolCallFormat.QWEN_XML -> QWEN_XML; ToolCallFormat.MINICPM_XML -> MINICPM_XML; ToolCallFormat.HERMES_JSON -> HERMES_JSON; else -> null }
        if (native != null) return ToolProtocolDetection(native, ToolProtocolSource.TEMPLATE_HEURISTIC, evidence.format, evidence.thinkingSupported,
            "Heuristic: the template markers match this format; the template is not pinned, so calls may be less reliable.")
        val note = when (evidence.format) {
            ToolCallFormat.AMBIGUOUS -> "The template has mixed or partial tool markers. The node's generic XML format is used."
            else -> "The template has no recognised tool format. The node's generic XML format is used."
        }
        val protocol = GENERIC.takeIf { !fixedSystemPrompt }
        return ToolProtocolDetection(protocol, if (protocol == null) ToolProtocolSource.NONE else ToolProtocolSource.NODE_GENERIC,
            evidence.format, evidence.thinkingSupported, note)
    }
    /** Native protocol of a pinned template only: no heuristic. */
    fun forTemplate(source: ByteArray): String? = templates[sha256Hex(source)]
    private fun sha256Hex(source: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256").digest(source)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}

/** How the protocol was chosen: a pinned template hash, a reading of the template markers, or the node's generic fallback. */
enum class ToolProtocolSource { VERIFIED_TEMPLATE, TEMPLATE_HEURISTIC, NODE_GENERIC, NONE }

data class ToolProtocolDetection(val protocol: String?, val source: ToolProtocolSource, val format: ToolCallFormat,
                                 val thinkingSupported: Boolean, val note: String)
