package nodellm.core

/** Kernel text parsers for diagnostics, and the actionable model size limit message. */
fun main() {
    // Field 12 is majflt; the command name contains spaces and a parenthesis, so counting starts after the last ')'.
    check(ProcessStat.majorFaults("123 (node) llm) S 1 2 3 4 5 6 7 8 77 9 0") == 77L)
    check(ProcessStat.majorFaults("42 (nodellm) R 1 1 1 1 1 1 1 1 0 3") == 0L)
    check(ProcessStat.majorFaults("") == null && ProcessStat.majorFaults("1 (x) S 1 2") == null)
    check(ProcessStat.majorFaults("1 (x) S 1 2 3 4 5 6 7 8 -1 0") == null)
    val message = ModelSizeLimit.exceeded(2L shl 30, 3L shl 30)
    check("Raise the model size limit in Administration" in message && "3072 MiB" in message && "2048 MiB" in message) { message }
    check(ModelSizeLimit.exceeded(2L shl 30).startsWith("This model is above"))
    println("Process stat checks passed: majflt field parsing and actionable size-limit message")
}
