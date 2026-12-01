package nodellm.android

import java.security.MessageDigest
import nodellm.core.FinishReason
import nodellm.core.GenerationOutcome
import nodellm.core.TurnWeight
import nodellm.gateway.ToolCallDiagnostics

/**
 * Diagnostics of one generation step. [sink] receives the always-on summary line (no user content); [excerptSink] receives the
 * bounded raw output and is connected by the app in debuggable builds only, like the tool-call excerpt.
 */
internal object GenerationStepLog {
    const val EXCERPT_CHARACTERS = 300
    @Volatile var sink: (String) -> Unit = {}
    @Volatile var excerptSink: (String) -> Unit = {}

    /** Logs the step when it ends and returns [outcome] unchanged. [turn] is the size class of the turn, [startedNanos] its start. */
    fun report(turn: TurnWeight, raw: RawOutputRecord, startedNanos: Long, outcome: GenerationOutcome, nowNanos: Long = System.nanoTime()): GenerationOutcome {
        val elapsedMs = (nowNanos - startedNanos) / 1_000_000
        sink(doneLine(turn, outcome.reason, outcome.promptTokens ?: -1, outcome.completionTokens ?: -1,
            outcome.timings?.reasoningTokens ?: -1, elapsedMs, raw.digestPrefix()))
        excerptSink(excerptLine(raw.length, raw.excerpt()))
        return outcome
    }

    internal fun doneLine(turn: TurnWeight, reason: FinishReason, promptTokens: Int, generatedTokens: Int, reasoningTokens: Int, elapsedMs: Long, rawSha: String): String =
        "Generation done turn=$turn finish=${reason.name} prompt=$promptTokens generated=$generatedTokens reasoning=$reasoningTokens ms=$elapsedMs rawSha=$rawSha"

    internal fun excerptLine(length: Int, text: String): String = "Raw output excerpt: length=$length text=\"$text\""
}

/** Raw model text of one step: a running SHA-256 and the first and last [GenerationStepLog.EXCERPT_CHARACTERS] characters. */
internal class RawOutputRecord {
    private val digest = MessageDigest.getInstance("SHA-256")
    private val head = StringBuilder()
    private val tail = StringBuilder()
    var length = 0; private set

    fun append(text: String) {
        digest.update(text.toByteArray(Charsets.UTF_8))
        length += text.length
        if (head.length < GenerationStepLog.EXCERPT_CHARACTERS) head.append(text.take(GenerationStepLog.EXCERPT_CHARACTERS - head.length))
        tail.append(text)
        if (tail.length > 2 * GenerationStepLog.EXCERPT_CHARACTERS) tail.delete(0, tail.length - GenerationStepLog.EXCERPT_CHARACTERS)
    }

    /** Forwards each chunk to [output] after recording it. */
    fun tee(output: (String) -> Unit): (String) -> Unit = { append(it); output(it) }

    /** First 12 hex characters of the SHA-256; call once, after the last chunk. */
    fun digestPrefix(): String = digest.digest().take(6).joinToString("") { "%02x".format(it) }

    /** The whole text when at most twice the excerpt size, otherwise head, an ellipsis and tail; control characters escaped. */
    fun excerpt(): String {
        val limit = 2 * GenerationStepLog.EXCERPT_CHARACTERS
        return if (length <= limit) ToolCallDiagnostics.escape(head.toString() + tail.takeLast(length - head.length).toString())
        else ToolCallDiagnostics.escape(head.toString()) + " ... " + ToolCallDiagnostics.escape(tail.takeLast(GenerationStepLog.EXCERPT_CHARACTERS).toString())
    }
}
