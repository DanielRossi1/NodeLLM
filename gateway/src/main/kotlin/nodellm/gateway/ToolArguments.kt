package nodellm.gateway

/** A refused tool argument. The message is written for the model and the API caller: which argument, the limit, how to fix it. */
internal class ToolArgumentError(message: String) : IllegalArgumentException(message), ClientSafeFailure {
    override val clientMessage: String get() = message.orEmpty()
}

/** Shared argument rules, so every tool refuses with a specific message instead of a bare "Failed requirement.". */
internal object ArgumentRules {
    fun fail(message: String): Nothing = throw ToolArgumentError(message)
    inline fun require(condition: Boolean, message: () -> String) { if (!condition) fail(message()) }

    /** [arguments] must hold every [required] name and nothing outside [required] + [optional]. */
    fun keys(arguments: Map<String, String>, required: Set<String>, optional: Set<String> = emptySet()) {
        val unknown = arguments.keys - required - optional
        require(unknown.isEmpty()) { "Unknown argument ${unknown.sorted().joinToString(", ")}. Use only: ${(required + optional).sorted().joinToString(", ")}." }
        val missing = required - arguments.keys
        require(missing.isEmpty()) { "Missing argument ${missing.sorted().joinToString(", ")}. Required: ${required.sorted().joinToString(", ")}." }
    }

    /** [value] must be [range] characters long; [advice] tells the caller what to do instead. */
    fun length(name: String, value: String, range: IntRange, advice: String = "") =
        require(value.length in range) {
            "$name is ${value.length} characters; it must be ${range.first} to ${range.last}.${if (advice.isEmpty()) "" else " $advice"}"
        }

    /** [value] must encode to at most [max] bytes (UTF-8). */
    fun bytes(name: String, value: String, max: Int, advice: String = "", min: Int = 0) {
        val size = value.toByteArray().size
        require(size in min..max) {
            val limit = if (min > 0) "${min} to ${max} bytes" else "$max bytes (${max / 1024} KiB)"
            "$name is $size bytes; the limit per call is $limit.${if (advice.isEmpty()) "" else " $advice"}"
        }
    }
}

/** Shared validation before permission admission or worker scheduling. */
internal object ToolArguments {
    fun validate(tool: String, arguments: Map<String,String>) {
        when (tool) {
            in CodeRunTool.NAMES -> CodeRunTool.validate(tool, arguments)
            "web.search" -> { ArgumentRules.keys(arguments, setOf("query")); ArgumentRules.length("query", arguments.getValue("query"), 1..600, "Shorten the search to its key words.")
                ArgumentRules.require(arguments.getValue("query").isNotBlank()) { "query is blank. Give the words to search for." } }
            "web.fetch" -> { ArgumentRules.keys(arguments, setOf("url"), setOf("offset")); PublicHttpsUrls.requireValid(arguments.getValue("url"));ToolText.offset(arguments) }
            ProjectWriteTool.NAME -> ProjectWriteTool.validate(arguments)
            ProjectWriteTool.READ -> ProjectWriteTool.validateRead(arguments)
            BuiltinSkills.NAME -> BuiltinSkills.validate(arguments)
            BuiltinSkills.RUN -> BuiltinSkills.validateRun(arguments)
            CsvTool.NAME -> CsvTool.validate(arguments)
            UserQuestion.NAME -> UserQuestion.validate(arguments)
            DocumentReadTool.NAME -> DocumentReadTool.validate(arguments)
            DeepResearch.NAME -> throw ToolUnavailable("Deep research is a conversation mode: enable it in the composer, not a direct tool call")
            else -> throw ToolUnavailable("Executor unavailable")
        }
    }
}
