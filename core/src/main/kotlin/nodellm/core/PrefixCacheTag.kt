package nodellm.core

/** Stable 16-hex-digit name of a model in the prompt cache: FNV-1a 64 over its identity fields, never the prompt text. */
object PrefixCacheTag {
    fun of(vararg identity: String): String {
        var hash = -0x340d631b7bdddcdbL // FNV offset basis 14695981039346656037
        for (byte in identity.joinToString("\u0000").toByteArray(Charsets.UTF_8)) {
            hash = hash xor (byte.toLong() and 0xff)
            hash *= 1099511628211L
        }
        return "%016x".format(hash)
    }
}
