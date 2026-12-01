package nodellm.core

/** The contract a structured grammar serves. Diagnostics name the kind and its size only, never the grammar text. */
enum class StructuredGrammarKind(val label: String) {
    RESPONSE_FORMAT("response-format"), FORCED_CALL("forced-call"), NO_CALL("no-call");

    companion object {
        /**
         * The one diagnostic line of a generation that has a grammar attached, or null when none is attached. The visual grammar is
         * compiled natively, so its size is reported as 0.
         */
        fun describe(parameters: GenerationParameters): String? = when {
            parameters.visualOutputFormat != VisualOutputFormat.NONE -> "Grammar attached: kind=visual bytes=0 format=${parameters.visualOutputFormat.name}"
            parameters.structuredGrammar.isNotEmpty() ->
                "Grammar attached: kind=${parameters.structuredGrammarKind?.label ?: "unspecified"} bytes=${parameters.structuredGrammar.toByteArray(Charsets.UTF_8).size}"
            else -> null
        }
    }
}
