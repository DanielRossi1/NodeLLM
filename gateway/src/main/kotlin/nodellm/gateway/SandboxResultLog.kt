package nodellm.gateway

/**
 * Diagnostic line for one finished sandbox run: exit status, byte counts of both streams and the stop flags. Output text is
 * never included. The phone logs it before it unbinds the isolated service, in debuggable builds only.
 */
object SandboxResultLog {
    fun describe(language: String, result: SandboxResult): String {
        val stdout = result.stdout.toByteArray(Charsets.UTF_8).size
        val stderr = result.stderr.toByteArray(Charsets.UTF_8).size
        return "Sandbox result: language=$language exit=${result.exitStatus} bytes=stdout:$stdout,stderr:$stderr " +
            "timedOut=${result.timedOut} truncated=${result.truncated}"
    }
}
