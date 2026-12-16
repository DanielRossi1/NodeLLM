package nodellm.gateway

/** Shared validation before permission admission or worker scheduling. */
internal object ToolArguments {
    fun validate(tool: String, arguments: Map<String,String>) {
        when (tool) {
            in CodeRunTool.NAMES -> CodeRunTool.validate(tool, arguments)
            "web.search" -> require(arguments.keys == setOf("query") && arguments.getValue("query").length in 1..600 && arguments.getValue("query").isNotBlank())
            "web.fetch" -> { require(arguments.keys in setOf(setOf("url"),setOf("url","offset"))); PublicHttpsUrls.requireValid(arguments.getValue("url"));ToolText.offset(arguments) }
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
