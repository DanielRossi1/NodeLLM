package nodellm.android

import java.security.MessageDigest
import nodellm.core.FinishReason
import nodellm.core.GenerationOutcome
import nodellm.core.GenerationTimings
import nodellm.core.TurnWeight
import nodellm.core.GenerationStepLog
import nodellm.core.RawOutputRecord

/** Generation step diagnostics: the always-on summary line carries sizes and a digest prefix, never the output text. */
fun main() {
    val line = GenerationStepLog.doneLine(TurnWeight.STANDARD, FinishReason.STOP, 485, 120, 40, 3700L, "0123456789ab")
    check(line == "Generation done turn=STANDARD finish=STOP prompt=485 generated=120 reasoning=40 ms=3700 rawSha=0123456789ab") { "done line: $line" }

    val short = RawOutputRecord()
    short.append("Ciao ")
    short.append("é\n")
    check(short.length == 7) { "length counts characters: ${short.length}" }
    check(short.digestPrefix() == sha12("Ciao é\n")) { "digest prefix of chunks equals digest of the whole text" }

    val text = "A".repeat(1000) + "B".repeat(1000)
    val long = RawOutputRecord()
    text.chunked(37).forEach { long.append(it) }
    check(long.length == text.length) { "length counts characters" }
    check(long.digestPrefix() == sha12(text)) { "digest covers the whole text" }

    val emptyRecord = RawOutputRecord()
    check(emptyRecord.length == 0 && emptyRecord.digestPrefix() == sha12("")) { "empty output" }

    val summary = mutableListOf<String>()
    GenerationStepLog.sink = { summary += it }
    val record = RawOutputRecord()
    record.append("segreto utente")
    val outcome = GenerationOutcome(FinishReason.LENGTH, 7, 9, timings = GenerationTimings(1, 2, 3, 4))
    val returned = GenerationStepLog.report(TurnWeight.SHORT, record, startedNanos = 1_000_000_000L, outcome = outcome, nowNanos = 1_250_000_000L)
    GenerationStepLog.sink = {}
    check(returned === outcome) { "report returns the outcome unchanged" }
    check(summary.single() == "Generation done turn=SHORT finish=LENGTH prompt=7 generated=9 reasoning=3 ms=250 rawSha=${sha12("segreto utente")}") { "summary: $summary" }
    check(!summary.single().contains("segreto")) { "summary carries no user content" }

    println("Generation step log checks passed: summary line, digest prefix, no output text, outcome unchanged")
}

private fun sha12(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).take(6).joinToString("") { "%02x".format(it) }
