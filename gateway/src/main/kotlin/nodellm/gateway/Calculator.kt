package nodellm.gateway

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * Arithmetic for the built-in calc tool: a recursive-descent parser over BigDecimal. No eval, no scripting engine.
 * Grammar: expression = term (("+" | "-") term)*; term = unary (("*" | "/" | "%") unary)*; unary = ("-" | "+") unary | power;
 * power = primary ("^" unary)? (right-associative: 2^3^2 is 512); primary = number | "(" expression ")" | function "(" arguments ")".
 * "%" is the remainder with the sign of the dividend. Results keep 60 significant digits; every result must lie within 10^±1000.
 */
internal object Calculator {
    const val MAX_EXPRESSION = 500
    const val MAX_DEPTH = 64
    const val MAX_EXPONENT = 1000
    private const val MAX_ADJUSTED_EXPONENT = 1000
    private const val MAX_ROUND_DIGITS = 20
    private const val SQRT_ITERATIONS = 200
    private val MC = MathContext(60, RoundingMode.HALF_EVEN)
    private val TWO = BigDecimal(2)

    /** The plain decimal text of [expression]'s value; invalid input throws IllegalArgumentException with the reason. */
    fun evaluate(expression: String): String {
        require(expression.isNotBlank()) { "The expression is empty" }
        require(expression.length <= MAX_EXPRESSION) { "The expression is longer than $MAX_EXPRESSION characters" }
        val parser = Parser(expression)
        val value = parser.expression()
        parser.end()
        return value.stripTrailingZeros().toPlainString()
    }

    private fun checked(value: BigDecimal): BigDecimal {
        if (value.signum() != 0) {
            val adjusted = value.precision() - value.scale() - 1
            require(adjusted in -MAX_ADJUSTED_EXPONENT..MAX_ADJUSTED_EXPONENT) { "The result is too large or too small (limit 10^±$MAX_ADJUSTED_EXPONENT)" }
        }
        return value
    }

    private fun sqrt(value: BigDecimal): BigDecimal {
        if (value.signum() == 0) return BigDecimal.ZERO
        // The root of a number with adjusted exponent e lies within a factor of ten of 10^floor(e/2): Newton converges from there.
        val adjusted = value.precision() - value.scale() - 1
        var guess = BigDecimal.ONE.scaleByPowerOfTen(Math.floorDiv(adjusted, 2))
        repeat(SQRT_ITERATIONS) {
            val next = guess.add(value.divide(guess, MC), MC).divide(TWO, MC)
            if (next.compareTo(guess) == 0) return next
            guess = next
        }
        return guess
    }

    private class Parser(private val text: String) {
        private var position = 0
        private var depth = 0

        fun end() { if (peek() != null) fail("Unexpected '${text[position]}' at position ${position + 1}") }

        fun expression(): BigDecimal {
            var value = term()
            while (true) {
                val operator = peek()
                if (operator != '+' && operator != '-') return value
                position++
                val right = term()
                value = checked(if (operator == '+') value.add(right, MC) else value.subtract(right, MC))
            }
        }

        private fun term(): BigDecimal {
            var value = unary()
            while (true) {
                val operator = peek()
                if (operator != '*' && operator != '/' && operator != '%') return value
                position++
                val right = unary()
                value = when (operator) {
                    '*' -> checked(value.multiply(right, MC))
                    else -> {
                        require(right.signum() != 0) { "Division by zero" }
                        checked(if (operator == '/') value.divide(right, MC) else value.remainder(right, MC))
                    }
                }
            }
        }

        private fun unary(): BigDecimal = when (peek()) {
            '-' -> { position++; nested { unary().negate() } }
            '+' -> { position++; nested { unary() } }
            else -> power()
        }

        private fun power(): BigDecimal {
            val base = primary()
            if (peek() != '^') return base
            position++
            val exponent = unary()
            require(exponent.stripTrailingZeros().scale() <= 0) { "An exponent must be a whole number" }
            require(exponent.abs() <= BigDecimal(MAX_EXPONENT)) { "An exponent must be between -$MAX_EXPONENT and $MAX_EXPONENT" }
            require(base.signum() != 0 || exponent.signum() > 0) { "Division by zero" }
            return checked(base.pow(exponent.toInt(), MC))
        }

        private fun primary(): BigDecimal {
            val next = peek() ?: fail("The expression ends unexpectedly")
            return when {
                next == '(' -> { position++; nested { expression().also { expect(')') } } }
                next.isDigit() || next == '.' -> number()
                next.isLetter() -> function()
                else -> fail("Unexpected '$next' at position ${position + 1}")
            }
        }

        private fun number(): BigDecimal {
            val start = position
            while (position < text.length && (text[position].isDigit() || text[position] == '.')) position++
            val literal = text.substring(start, position)
            if (literal.count { it == '.' } > 1 || literal.none { it.isDigit() }) fail("Invalid number '$literal' at position ${start + 1}")
            return checked(BigDecimal(literal))
        }

        private fun function(): BigDecimal {
            val start = position
            while (position < text.length && text[position].isLetter()) position++
            val name = text.substring(start, position).lowercase()
            if (peek() != '(') fail("Unknown name '$name' at position ${start + 1}: use a number or a function such as sqrt(x)")
            position++
            val arguments = nested { arguments() }
            return apply(name, arguments)
        }

        private fun arguments(): List<BigDecimal> {
            val values = mutableListOf<BigDecimal>()
            if (peek() != ')') do { values += expression() } while (consume(','))
            expect(')')
            return values
        }

        private fun apply(name: String, arguments: List<BigDecimal>): BigDecimal {
            fun arity(count: Int) = require(arguments.size == count) { "$name takes $count argument${if (count == 1) "" else "s"}" }
            return when (name) {
                "sqrt" -> { arity(1); require(arguments[0].signum() >= 0) { "sqrt of a negative number" }; checked(sqrt(arguments[0])) }
                "abs" -> { arity(1); arguments[0].abs() }
                "min" -> { require(arguments.isNotEmpty()) { "min takes at least one argument" }; arguments.reduce { a, b -> if (a <= b) a else b } }
                "max" -> { require(arguments.isNotEmpty()) { "max takes at least one argument" }; arguments.reduce { a, b -> if (a >= b) a else b } }
                "round" -> {
                    require(arguments.size in 1..2) { "round takes one or two arguments" }
                    val places = arguments.getOrNull(1)?.let { wholeNumber(it, MAX_ROUND_DIGITS, "round digits") } ?: 0
                    arguments[0].setScale(places, RoundingMode.HALF_UP)
                }
                else -> fail("Unknown function '$name'")
            }
        }

        private fun wholeNumber(value: BigDecimal, maximum: Int, label: String): Int {
            require(value.stripTrailingZeros().scale() <= 0 && value.signum() >= 0 && value <= BigDecimal(maximum)) { "$label must be a whole number from 0 to $maximum" }
            return value.toInt()
        }

        private fun <T> nested(block: () -> T): T {
            depth++
            try {
                require(depth <= MAX_DEPTH) { "The expression nests deeper than $MAX_DEPTH levels" }
                return block()
            } finally { depth-- }
        }

        private fun peek(): Char? {
            while (position < text.length && text[position].isWhitespace()) position++
            return text.getOrNull(position)
        }

        private fun consume(expected: Char): Boolean = (peek() == expected).also { if (it) position++ }
        private fun expect(expected: Char) { if (!consume(expected)) fail("Expected '$expected' at position ${position + 1}") }
        private fun fail(message: String): Nothing = throw IllegalArgumentException(message)
    }
}
