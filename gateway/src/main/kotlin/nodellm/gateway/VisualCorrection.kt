package nodellm.gateway

/** A constrained correction is data, never a tool turn. Reasoning markers inside its JSON are literal data. */
internal object VisualCorrection {
    fun turn(raw: String, prefilled: Boolean = false): ModelTurn {
        val text = raw.trimStart()
        if (text.startsWith("```")) return ModelTurn(text, emptyList())
        val close = ReasoningText.prefixEnd(text, prefilled)
        if (close < 0) return if (text.startsWith(ReasoningText.OPEN)) ModelTurn("", emptyList(), text.removePrefix(ReasoningText.OPEN).trim().ifEmpty { null })
            else ModelTurn(ReasoningText.stripOrphans(text).trim(), emptyList())
        return ModelTurn(ReasoningText.stripOrphans(text.substring(close + ReasoningText.CLOSE.length)).trimStart(), emptyList(),
            text.substring(0, close).removePrefix(ReasoningText.OPEN).trim().ifEmpty { null })
    }
}
