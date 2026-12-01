package nodellm.gateway

import com.google.gson.JsonObject

/** Strict field readers for administration bodies: exact keys, exact JSON types. */
internal class JsonFields(body: ByteArray, keys: Set<String>, optional: Set<String> = emptySet(), maximumBytes: Int = 65_536) {
    val data: JsonObject = JsonInput.objectFrom(body, maximumBytes).also {
        require(it.keySet().containsAll(keys) && it.keySet().all { key -> key in keys || key in optional }) { "Unexpected fields" }
    }
    fun has(name: String) = data.has(name)
    fun long(name: String): Long {
        val value = data.get(name)
        require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber)
        return runCatching { value.asBigDecimal.longValueExact() }.getOrElse { throw IllegalArgumentException("Invalid integer") }
    }
    fun int(name: String): Int = runCatching { Math.toIntExact(long(name)) }.getOrElse { throw IllegalArgumentException("Invalid integer") }
    fun string(name: String, maximum: Int): String {
        val value = data.get(name)
        require(value.isJsonPrimitive && value.asJsonPrimitive.isString)
        return value.asString.also { require(it.length <= maximum) }
    }
}
