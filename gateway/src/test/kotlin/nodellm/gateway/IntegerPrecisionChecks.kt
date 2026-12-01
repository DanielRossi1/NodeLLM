package nodellm.gateway

/** Regression (23 November, phone): 2**61-1 in code.run returned 2305843009213694000 and was reported as exact. Integers
 *  beyond 2^53 from JavaScript now carry a note; exact small results and other tools stay unchanged. */
fun main() {
    val rounded = ToolExecution("2305843009213694000\n")
    val noted = IntegerPrecision.annotate("javascript", rounded)
    check(IntegerPrecision.NOTE in noted.output && noted.output.startsWith("2305843009213694000")) { noted.output }
    check(IntegerPrecision.annotate("javascript", ToolExecution("9007199254740991\n")) == ToolExecution("9007199254740991\n")) { "2^53-1 is exact" }
    check(IntegerPrecision.annotate("javascript", ToolExecution("9007199254740992\n")).output.contains(IntegerPrecision.NOTE)) { "2^53 is the first inexact integer" }
    // BigInt output (2n**61n-1n) is exact and printed without the "n" suffix; the note stays because the same text is also a Number result.
    check(IntegerPrecision.beyondSafe("2305843009213693951\n") && IntegerPrecision.beyondSafe("-9007199254740993"))
    check(!IntegerPrecision.beyondSafe("v1.2345678901234567 and x9999999999999999 and 3.14") && !IntegerPrecision.beyondSafe("1234567890123456"))
    check(IntegerPrecision.annotate("python", rounded) == rounded && IntegerPrecision.annotate("javascript", ToolExecution("2305843009213694000", failed = true)).output == "2305843009213694000")
    println("Integer precision checks passed: JavaScript integers beyond 2^53 carry the BigInt note, safe values and other tools do not")
}
