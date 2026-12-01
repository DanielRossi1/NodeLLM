package nodellm.gateway

import com.google.gson.JsonElement
import kotlin.math.abs

/** Same parsed-number contract as Number.isSafeInteger; literal string IDs are never rewritten. */
internal object VisualId {
    fun text(value: JsonElement?): String? {
        if (value == null || !value.isJsonPrimitive) return null
        val primitive = value.asJsonPrimitive
        val text = when {
            primitive.isString -> primitive.asString
            primitive.isBoolean -> primitive.asBoolean.toString()
            primitive.isNumber -> {
                val number = primitive.asDouble
                if (!number.isFinite() || abs(number) > 9_007_199_254_740_991.0 || number % 1.0 != 0.0) return null
                number.toLong().toString()
            }
            else -> return null
        }
        return text.takeIf { it.isNotEmpty() && it.length <= 40 }
    }
}
