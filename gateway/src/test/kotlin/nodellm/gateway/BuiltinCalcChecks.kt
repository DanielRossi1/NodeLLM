package nodellm.gateway

/** Host check: the calc parser's grammar, precedence, limits and error messages. Nothing here evaluates code. */
fun main() {
    fun calc(expression: String) = Calculator.evaluate(expression)
    fun rejected(expression: String, reason: String): Boolean = runCatching { calc(expression) }.exceptionOrNull()
        .let { it is IllegalArgumentException && it.message.orEmpty().contains(reason) }

    // Arithmetic and precedence.
    check(calc("17*23") == "391") { "17*23" }
    check(calc("2+3*4") == "14" && calc("(2+3)*4") == "20") { "precedence and parentheses" }
    check(calc("10-4-3") == "3") { "- is left-associative" }
    check(calc("100/10/5") == "2") { "/ is left-associative" }
    check(calc("2^3^2") == "512") { "^ is right-associative" }
    check(calc("-2^2") == "-4") { "unary minus binds looser than ^" }
    check(calc("2^-1") == "0.5" && calc("2^0") == "1") { "negative and zero exponents" }
    check(calc("--3") == "3" && calc("-(2+3)") == "-5" && calc("+4") == "4") { "unary signs" }
    check(calc("1.5*4") == "6" && calc("0.1+0.2") == "0.3" && calc(".5+.25") == "0.75") { "decimals are exact" }
    check(calc("7 % 3") == "1" && calc("-7 % 3") == "-1") { "% is the remainder with the dividend's sign" }
    check(calc("1000000 * 1000000") == "1000000000000") { "large products stay exact" }
    check(calc("1^1000") == "1") { "the exponent limit is inclusive" }

    // Functions.
    check(calc("sqrt(16)") == "4" && calc("sqrt(2)").startsWith("1.41421356237309504880")) { "sqrt" }
    check(calc("abs(-3.5)") == "3.5" && calc("min(4, 2, 9)") == "2" && calc("max(4,2,9)") == "9") { "abs, min, max" }
    check(calc("round(2.5)") == "3" && calc("round(3.14159, 2)") == "3.14" && calc("round(-1.5)") == "-2") { "round" }

    // Limits: length, nesting, exponent and result size.
    check(calc("1+".repeat(249) + "1") == "250") { "a 499-character expression is accepted" }
    check(rejected("1+".repeat(250) + "1", "longer than 500")) { "expressions over 500 characters are refused" }
    check(calc("(".repeat(64) + "1" + ")".repeat(64)) == "1") { "64 levels of nesting are accepted" }
    check(rejected("(".repeat(65) + "1" + ")".repeat(65), "nests deeper than 64")) { "65 levels of nesting are refused" }
    check(rejected("-".repeat(65) + "1", "nests deeper than 64")) { "a chain of unary signs counts as nesting" }
    check(rejected("2^1001", "between -1000 and 1000") && rejected("2^-1001", "between -1000 and 1000")) { "exponent magnitude is capped" }
    check(rejected("2^0.5", "whole number")) { "fractional exponents are refused" }
    check(rejected("(9^999)^999", "10^±1000")) { "a result beyond 10^±1000 is refused" }

    // Abuse cases must end quickly with a clear error, never hang or exhaust memory.
    val started = System.nanoTime()
    for (abuse in listOf("9^9^9", "9^999^9", "(9^999)^999", "2^1000^2", "10^1000*10^1000", "((((9))))^(9^9)")) {
        check(runCatching { calc(abuse) }.isFailure) { "$abuse is refused" }
    }
    check((System.nanoTime() - started) / 1_000_000 < 1_000) { "abuse cases finish within one second" }

    // Division by zero and malformed input.
    check(rejected("1/0", "Division by zero") && rejected("5 % 0", "Division by zero") && rejected("0^-1", "Division by zero")) { "division by zero" }
    check(rejected("sqrt(-1)", "negative")) { "sqrt of a negative number" }
    check(rejected("", "empty") && rejected("   ", "empty")) { "an empty expression" }
    check(rejected("2 +", "ends unexpectedly") && rejected("2 * (3", "Expected ')'")) { "incomplete expressions" }
    check(rejected("2 3", "Unexpected '3' at position 3")) { "two numbers in a row" }
    check(rejected("1e5", "Unexpected 'e'")) { "scientific notation is not accepted" }
    check(rejected("1..2", "Invalid number")) { "a number with two points" }
    check(rejected("foo", "Unknown name 'foo'") && rejected("cos(1)", "Unknown function 'cos'") && rejected("#", "Unexpected '#'")) { "unknown names and symbols" }
    check(rejected("min()", "at least one") && rejected("abs(1, 2)", "takes 1 argument") && rejected("sqrt()", "takes 1 argument")) { "argument counts" }
    check(rejected("round(1.5, 2.5)", "whole number") && rejected("round(1.5, 21)", "whole number")) { "round digits are limited" }
    println("Built-in calc checks passed: precedence, associativity, unary signs, decimals, functions, length/depth/exponent/result caps, abuse cases under one second, division by zero, garbage input")
}
