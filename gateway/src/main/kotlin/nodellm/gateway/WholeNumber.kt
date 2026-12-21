package nodellm.gateway

import com.google.gson.JsonElement

/** The one strict reader for whole JSON numbers in untrusted input. A missing value, a string, a boolean, a fraction or a
 *  value outside the target range is a client error ([InvalidField], HTTP 400) naming the field; never an arithmetic failure. */
internal object WholeNumber {
    fun long(value: JsonElement?, name: String): Long {
        if (value == null || !value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) throw InvalidField("\"$name\" must be a whole number.", name)
        val number = value.asBigDecimal
        if (number.stripTrailingZeros().scale() > 0) throw InvalidField("\"$name\" must be a whole number.", name)
        return runCatching { number.longValueExact() }
            .getOrElse { throw InvalidField("\"$name\" must be a whole number from ${Long.MIN_VALUE} to ${Long.MAX_VALUE}.", name) }
    }

    fun int(value: JsonElement?, name: String): Int {
        val number = long(value, name)
        if (number !in Int.MIN_VALUE..Int.MAX_VALUE) throw InvalidField("\"$name\" must be a whole number from ${Int.MIN_VALUE} to ${Int.MAX_VALUE}.", name)
        return number.toInt()
    }
}
