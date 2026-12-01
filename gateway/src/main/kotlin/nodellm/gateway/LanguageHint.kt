package nodellm.gateway

/** A SyntaxError from a language that does not match the code (Python sent to JavaScript or the reverse) names the right language.
 *  The failed result keeps its original text; only a hint line is appended, and only on this error shape. */
internal object LanguageHint {
    /** [ready] holds the ids of languages that can run now; the hint names another one only when it is ready. */
    fun annotate(language: SandboxLanguage, code: String, execution: ToolExecution, ready: Set<String>): ToolExecution {
        if (!execution.failed || !execution.output.contains("SyntaxError")) return execution
        val other = SandboxLanguages.all.firstOrNull { it.compiled && it.id != language.id && it.markers.any { marker -> marker.containsMatchIn(code) } }
            ?: return execution
        val hint = if (other.id in ready) "This tool runs ${language.label}. Use ${CodeRunTool.NAME} with language \"${other.id}\" for ${other.label}."
            else "Rewrite in ${language.label}."
        return execution.copy(output = execution.output.trimEnd() + "\n\n" + hint)
    }
}
