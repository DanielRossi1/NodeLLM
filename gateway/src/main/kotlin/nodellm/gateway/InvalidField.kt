package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/** A client mistake in a request body. The message names the field and the expected form; it never carries internals. */
class InvalidField(message: String) : IllegalArgumentException(message)

/** Typed readers for request parsers: every failure names the field and the value it expects. */
object Field {
    fun onlyKeys(data: JsonObject, allowed: Set<String>) {
        data.keySet().firstOrNull { it !in allowed }?.let { throw InvalidField("Unsupported field \"$it\".") }
    }

    /** Absent or null is "required"; any other non-string is "must be a string". */
    fun string(value: JsonElement?, name: String): String {
        if (value == null) throw InvalidField("\"$name\" is required.")
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) throw InvalidField("\"$name\" must be a string.")
        return value.asString
    }

    fun nonBlank(value: JsonElement?, name: String): String =
        string(value, name).also { if (it.isBlank()) throw InvalidField("\"$name\" must not be empty.") }

    fun boolean(value: JsonElement?, name: String): Boolean {
        if (value == null || !value.isJsonPrimitive || !value.asJsonPrimitive.isBoolean) throw InvalidField("\"$name\" must be true or false.")
        return value.asBoolean
    }

    fun number(value: JsonElement?, name: String): Double {
        if (value == null || !value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) throw InvalidField("\"$name\" must be a number.")
        return value.asDouble
    }

    fun array(value: JsonElement?, name: String): JsonArray {
        if (value == null || !value.isJsonArray) throw InvalidField("\"$name\" must be an array.")
        return value.asJsonArray
    }

    fun inRange(name: String, value: Long, range: LongRange): Long {
        if (value !in range) throw InvalidField("\"$name\" must be between ${range.first} and ${range.last}.")
        return value
    }

    fun obj(value: JsonElement?, name: String): JsonObject {
        if (value == null || !value.isJsonObject) throw InvalidField("\"$name\" must be an object.")
        return value.asJsonObject
    }
}
