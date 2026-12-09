package nodellm.core

/**
 * Tokens of the part of a chat prompt that every turn repeats (server instructions, skills, tool schemas, tool format).
 * The model's tokenizer is only available once it is loaded, so before a load this is an estimate from the rendered text;
 * [RollingContext] reports the exact count in its overflow message.
 */
object FixedPrompt {
    /** English-leaning text with JSON-like schemas costs about this many characters per token (checked against a measured 1204-token prompt). */
    const val CHARS_PER_TOKEN = 3.5
    /** Chat template markers around the system message and the generation prompt. */
    const val TEMPLATE_TOKENS = 40

    /** What the chat template and the call grammar add around each tool schema (the text alone undercounted a measured 1204-token prompt at 658). */
    const val TOOL_TEMPLATE_TOKENS = 270

    fun estimate(parts: List<String>, tools: Int = 0): Int =
        TEMPLATE_TOKENS + tools * TOOL_TEMPLATE_TOKENS + Math.ceil(parts.sumOf { it.length } / CHARS_PER_TOKEN).toInt()

    /** The text of a tool as the prompt carries it: name, description and every argument with its description. */
    fun text(tool: ModelTool): String = tool.name + " " + tool.description + tool.arguments.joinToString("") { (name, description) -> " $name $description" }
}
