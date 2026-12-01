package nodellm.android

import java.security.MessageDigest
import nodellm.core.FinishReason
import nodellm.core.GenerationOutcome
import nodellm.core.GenerationTimings
import nodellm.core.TurnWeight

/** Generation step diagnostics: the always-on summary line, bounded raw excerpts, and the digest prefix. */
fun main() {
    val line = GenerationStepLog.doneLine(TurnWeight.STANDARD, FinishReason.STOP, 485, 120, 40, 3700L, "0123456789ab")
    check(line == "Generation done turn=STANDARD finish=STOP prompt=485 generated=120 reasoning=40 ms=3700 rawSha=0123456789ab") { "done line: $line" }

    val short = RawOutputRecord()
    short.append("Ciao ")
    short.append("é\n")
    check(short.excerpt() == "Ciao é\\u000a") { "short text is whole and escaped: ${short.excerpt()}" }
    check(short.digestPrefix() == sha12("Ciao é\n")) { "digest prefix of chunks equals digest of the whole text" }

    val text = "A".repeat(1000) + "B".repeat(1000)
    val long = RawOutputRecord()
    text.chunked(37).forEach { long.append(it) }
    check(long.length == text.length) { "length counts characters" }
    check(long.excerpt() == "A".repeat(300) + " ... " + "B".repeat(300)) { "long text keeps head and tail only" }
    check(long.digestPrefix() == sha12(text)) { "digest covers the whole text, not the excerpt" }

    val middle = RawOutputRecord()
    val mid = "X".repeat(300) + "Y".repeat(200) + "Z".repeat(100)
    middle.append(mid)
    check(middle.excerpt() == mid) { "600 characters or fewer are shown whole" }
    val middleLong = RawOutputRecord()
    val wide = "H".repeat(300) + "M".repeat(100) + "T".repeat(300) + "E".repeat(50)
    middleLong.append(wide)
    check(middleLong.excerpt() == "H".repeat(300) + " ... " + "T".repeat(250) + "E".repeat(50)) { "tail is the last 300 characters" }

    val emptyRecord = RawOutputRecord()
    check(emptyRecord.excerpt() == "" && emptyRecord.length == 0) { "empty output" }

    val summary = mutableListOf<String>()
    val excerpts = mutableListOf<String>()
    GenerationStepLog.sink = { summary += it }
    GenerationStepLog.excerptSink = { excerpts += it }
    val record = RawOutputRecord()
    record.append("segreto utente")
    val outcome = GenerationOutcome(FinishReason.LENGTH, 7, 9, timings = GenerationTimings(1, 2, 3, 4))
    val returned = GenerationStepLog.report(TurnWeight.SHORT, record, startedNanos = 1_000_000_000L, outcome = outcome, nowNanos = 1_250_000_000L)
    GenerationStepLog.sink = {}
    GenerationStepLog.excerptSink = {}
    check(returned === outcome) { "report returns the outcome unchanged" }
    check(summary.single() == "Generation done turn=SHORT finish=LENGTH prompt=7 generated=9 reasoning=3 ms=250 rawSha=${sha12("segreto utente")}") { "summary: $summary" }
    check(excerpts.single() == "Raw output excerpt: length=14 text=\"segreto utente\"") { "excerpt: $excerpts" }
    check(!summary.single().contains("segreto")) { "summary carries no user content" }

    println("Generation step log checks passed: summary line, bounded excerpts, digest prefix, outcome unchanged")
}

private fun sha12(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).take(6).joinToString("") { "%02x".format(it) }
