package nodellm.gateway

/**
 * Structured result of one sandboxed run. Native protocol (every language): the first line is OK or ERROR, the rest is the body.
 * A body may split stdout and stderr with the record separator U+001E; without it, an OK body is stdout and an ERROR body is stderr.
 */
data class SandboxResult(val stdout: String, val stderr: String, val exitStatus: Int, val timedOut: Boolean, val truncated: Boolean) {
    companion object {
        const val SEPARATOR = '\u001E'
        /** Python, Lua and JavaScript: "<Language> time limit exceeded"; SQLite: "Error at line N: execution time limit exceeded (T ms)". */
        private val TIME_LIMIT_LINE = Regex("""(?m)^(?:Error at line \d+: )?(?:Python |Lua |JavaScript |execution )time limit exceeded""")
        fun parse(raw: String, limits: SandboxLimits): SandboxResult {
            val status = raw.substringBefore('\n')
            if (status != "OK" && status != "ERROR") return failure("Sandbox returned an invalid result.")
            val body = if ('\n' in raw) raw.substringAfter('\n') else ""
            val (stdout, stderr) = when {
                SEPARATOR in body -> body.substringBefore(SEPARATOR) to body.substringAfter(SEPARATOR)
                status == "OK" -> body to ""
                else -> "" to body
            }
            val outStdout = bounded(stdout, limits.outputBytes)
            val outStderr = bounded(stderr, limits.outputBytes)
            // The native protocol has no timeout flag; every runtime writes the same "time limit exceeded" line when its own deadline stops a run.
            val timedOut = status == "ERROR" && TIME_LIMIT_LINE.containsMatchIn(stderr)
            return SandboxResult(outStdout.first, outStderr.first, if (status == "OK") 0 else 1, timedOut, outStdout.second || outStderr.second)
        }
        /** The phone stopped the run at its external limit; the partial output is not available. */
        fun timeout(): SandboxResult = SandboxResult("", "", 1, true, false)
        private fun failure(message: String) = SandboxResult("", message, 1, false, false)
        /** Cuts UTF-8 text to [maximum] bytes on a character boundary; reports whether anything was cut. */
        private fun bounded(text: String, maximum: Int): Pair<String, Boolean> {
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size <= maximum) return text to false
            return String(bytes, 0, maximum, Charsets.UTF_8).trimEnd('�') to true
        }
    }

    /** The tool result: the UI reads the full report, the model its compact copy (see [CodeRunReport]); Work and the API read the metadata. */
    fun toExecution(language: SandboxLanguage): ToolExecution = ToolExecution(CodeRunReport.text(this, language),
        failed = timedOut || exitStatus != 0, modelOutput = CodeRunReport.modelText(this, language), metadata = mapOf("runtime" to language.runtime,
            "language" to language.id, "stdout" to stdout, "stderr" to stderr, "exitStatus" to exitStatus, "timedOut" to timedOut,
            "exception" to CodeRunReport.exceptionOf(this), "truncated" to truncated, "timeoutMs" to language.limits.timeoutMs,
            "externalTimeoutMs" to language.limits.externalTimeoutMs, "memoryLimitBytes" to language.limits.memoryBytes,
            "outputLimitBytes" to language.limits.outputBytes))
}
