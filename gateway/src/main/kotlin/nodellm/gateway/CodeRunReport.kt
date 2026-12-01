package nodellm.gateway

/**
 * Model-facing text and card fields of one code run. Every run states its source, status and both streams: an empty stream
 * is written as "(empty)" (stdout says "nothing was printed"), so the model never has to assume what a run printed.
 */
internal object CodeRunReport {
    const val EMPTY = "(empty)"
    const val EMPTY_STDOUT = "(empty — nothing was printed)"
    private const val MAX_EXCEPTION_CHARS = 512
    private const val MAX_PATH_CHARS = 160
    private const val FAILED_PREFIX = "FAILED "

    /** "ok (exit 0)", "error (exit N)" or the time limit. */
    fun status(result: SandboxResult, language: SandboxLanguage): String = when {
        result.timedOut -> "stopped: the ${language.limits.externalTimeoutMs / 1000}-second limit was reached"
        result.exitStatus == 0 -> "ok (exit 0)"
        else -> "error (exit ${result.exitStatus})"
    }

    /**
     * Summary of a failed run: every "FAILED" test line (test mode names the file, line, source and compared values), then the
     * last non-blank stderr line, which names the exception ("NameError: x") or the test totals. Capped; empty when the run passed.
     */
    fun exceptionOf(result: SandboxResult): String {
        if (result.exitStatus == 0) return ""
        val failures = (result.stdout + "\n" + result.stderr).lineSequence().map { it.trim() }.filter { it.startsWith(FAILED_PREFIX) }.toList()
        val last = result.stderr.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
        return (failures + listOfNotNull(last?.takeUnless { it in failures })).joinToString(" | ").take(MAX_EXCEPTION_CHARS)
    }

    /** One stream as text: a single trailing newline is dropped, and an empty stream reads [EMPTY]. */
    fun stream(text: String): String = text.removeSuffix("\n").ifEmpty { EMPTY }

    /** Standard output: an empty one says outright that nothing was printed, so a test that never ran is not read as passed. */
    fun stdout(text: String): String = text.removeSuffix("\n").ifEmpty { null }?.let { "stdout:\n$it" } ?: "stdout: $EMPTY_STDOUT"

    fun text(result: SandboxResult, language: SandboxLanguage): String = buildString {
        appendLine("Status: ${status(result, language)}")
        exceptionOf(result).takeIf { it.isNotEmpty() }?.let { appendLine("Exception: $it") }
        if (result.truncated) appendLine("Output was cut at the size limit.")
        append(stdout(result.stdout)).append("\nstderr:\n").append(stream(result.stderr))
    }

    /** Each stream in the model's copy keeps this many characters at its head and its tail; the full text stays in the UI record. */
    const val MODEL_STREAM = 800

    /** The model's copy of a run: status, exception and both streams, each cut to its head and tail, so the traceback start and end survive. */
    fun modelText(result: SandboxResult, language: SandboxLanguage): String = buildString {
        appendLine("Status: ${status(result, language)}")
        exceptionOf(result).takeIf { it.isNotEmpty() }?.let { appendLine("Exception: $it") }
        if (result.truncated) appendLine("Output was cut at the size limit.")
        append(ToolText.headAndTail(stdout(result.stdout), MODEL_STREAM)).append("\nstderr:\n").append(ToolText.headAndTail(stream(result.stderr), MODEL_STREAM))
    }

    /** Puts the source first, where the model reads it: the project file path, or inline code. */
    fun withSource(execution: ToolExecution, path: String?): ToolExecution {
        val source = path?.let { "file ${it.take(MAX_PATH_CHARS)}" } ?: "inline code"
        return execution.copy(output = "Source: $source\n${execution.output}", metadata = execution.metadata + ("source" to source),
            modelOutput = execution.modelOutput?.let { "Source: $source\n$it" })
    }
}
