package nodellm.gateway

import java.math.BigInteger

/** JavaScript numbers are IEEE doubles, so an integer beyond 2^53 printed by a JavaScript run may be rounded (2**61-1 prints as
 *  2305843009213694000). The note is added for the model only; the printed output itself is never changed. */
internal object IntegerPrecision {
    const val LANGUAGE = "javascript"
    const val NOTE = "Note: an integer beyond 2^53 may be inexact if it came from a JavaScript Number; use BigInt for exact integers."
    private val safeLimit = BigInteger.valueOf(9_007_199_254_740_991L)
    private val integer = Regex("(?<![\\w.])-?\\d{16,}(?![\\w.])")

    /** Adds [NOTE] when a successful JavaScript run printed an integer whose magnitude exceeds Number.MAX_SAFE_INTEGER. */
    fun annotate(languageId: String, execution: ToolExecution): ToolExecution =
        if (languageId != LANGUAGE || execution.failed || !beyondSafe(execution.output)) execution
        else execution.copy(output = execution.output.trimEnd() + "\n\n" + NOTE)

    fun beyondSafe(text: String): Boolean = integer.findAll(text).any { it.value.toBigInteger().abs() > safeLimit }
}
