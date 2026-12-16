package nodellm.core

import java.security.MessageDigest
import nodellm.core.FinishReason
import nodellm.core.GenerationOutcome
import nodellm.core.TurnWeight

/**
 * Diagnostics of one generation step. [sink] receives the always-on summary line, which carries only sizes, counts, timings and a
 * digest prefix. Model output is never written to logcat, in any build: the text stays in the chat history and the run record.
 */
internal object GenerationStepLog {
    @Volatile var sink: (String) -> Unit = {}

    /** Logs the step when it ends and returns [outcome] unchanged. [turn] is the size class of the turn, [startedNanos] its start. */
    fun report(turn: TurnWeight, raw: RawOutputRecord, startedNanos: Long, outcome: GenerationOutcome, nowNanos: Long = System.nanoTime()): GenerationOutcome {
        val elapsedMs = (nowNanos - startedNanos) / 1_000_000
        sink(doneLine(turn, outcome.reason, outcome.promptTokens ?: -1, outcome.completionTokens ?: -1,
            outcome.timings?.reasoningTokens ?: -1, elapsedMs, raw.digestPrefix()))
        return outcome
    }

    internal fun doneLine(turn: TurnWeight, reason: FinishReason, promptTokens: Int, generatedTokens: Int, reasoningTokens: Int, elapsedMs: Long, rawSha: String): String =
        "Generation done turn=$turn finish=${reason.name} prompt=$promptTokens generated=$generatedTokens reasoning=$reasoningTokens ms=$elapsedMs rawSha=$rawSha"
}

/** Raw model text of one step, kept as a running SHA-256 and a character count only. */
internal class RawOutputRecord {
    private val digest = MessageDigest.getInstance("SHA-256")
    var length = 0; private set

    fun append(text: String) {
        digest.update(text.toByteArray(Charsets.UTF_8))
        length += text.length
    }

    /** Forwards each chunk to [output] after recording it. */
    fun tee(output: (String) -> Unit): (String) -> Unit = { append(it); output(it) }

    /** First 12 hex characters of the SHA-256; call once, after the last chunk. */
    fun digestPrefix(): String = digest.digest().take(6).joinToString("") { "%02x".format(it) }
}
