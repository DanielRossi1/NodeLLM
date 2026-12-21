package nodellm.gateway

import com.google.gson.JsonElement
import com.google.gson.TypeAdapter
import com.google.gson.annotations.JsonAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter

/**
 * How the master trusts the certificate of one external MCP server, stored as "tlsTrust" in the server record.
 * SYSTEM (also the meaning of a record without the field) uses the platform trust store. PINNED accepts exactly one leaf
 * certificate, identified by the SHA-256 of its DER encoding; USER_CA adds the certificates the user installed on the phone.
 */
enum class TrustMode(val wire: String) {
    SYSTEM("system"), PINNED("pinned"), USER_CA("userCa");

    companion object {
        fun named(wire: String): TrustMode? = entries.firstOrNull { it.wire == wire }
    }
}

/** Gson writes [TrustMode] as its wire name ("system", "pinned", "userCa"), not as the Kotlin constant name. */
internal class TrustModeAdapter : TypeAdapter<TrustMode>() {
    override fun write(out: JsonWriter, value: TrustMode?) { out.value(value?.wire) }
    override fun read(input: JsonReader): TrustMode? = input.nextString()?.let(TrustMode::named)
}

/** A server's trust setting. [sha256] is set exactly when [mode] is PINNED: 64 lower-case hex digits of the leaf DER. */
data class TlsTrust(@field:JsonAdapter(TrustModeAdapter::class) val mode: TrustMode, val sha256: String? = null) {

    /** What the admin API returns: the mode, and the fingerprint only for a pinned server. */
    fun view(): Map<String, String> = if (mode == TrustMode.PINNED) mapOf("mode" to mode.wire, "sha256" to sha256.orEmpty()) else mapOf("mode" to mode.wire)

    companion object {
        val SYSTEM = TlsTrust(TrustMode.SYSTEM)
        private val fingerprint = Regex("[0-9a-fA-F]{64}")

        /**
         * Strict reader for a "tlsTrust" object: keys exactly mode and sha256, sha256 required for pinned and refused otherwise.
         * An absent field is the system setting, so records written before this field existed load unchanged.
         */
        fun fromJson(element: JsonElement?): TlsTrust {
            if (element == null) return SYSTEM
            require(element.isJsonObject) { "tlsTrust must be an object such as {\"mode\":\"system\"}" }
            val data = element.asJsonObject
            require(data.keySet().all { it == "mode" || it == "sha256" }) { "tlsTrust takes only mode and sha256" }
            val modeText = data.get("mode")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            val mode = modeText?.let(TrustMode::named) ?: throw IllegalArgumentException("tlsTrust.mode must be system, pinned or userCa")
            if (mode != TrustMode.PINNED) {
                require(!data.has("sha256")) { "tlsTrust.sha256 is only used with mode pinned" }
                return TlsTrust(mode)
            }
            val digest = data.get("sha256")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            val pin = digest?.takeIf { fingerprint.matches(it) } ?: throw IllegalArgumentException("tlsTrust.sha256 must be 64 hexadecimal characters")
            return TlsTrust(TrustMode.PINNED, pin.lowercase())
        }
    }
}
