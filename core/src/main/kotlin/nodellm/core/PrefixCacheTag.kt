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

    /**
     * Tag of one model file. The registry's SHA-256 is part of it when known, so a replaced file that keeps its name, size and
     * modification time (a restored backup, a same-size re-download) never reuses the snapshots of the file it replaced.
     */
    fun ofModelFile(name: String, size: Long, modified: Long, sha256: String?): String =
        if (sha256 == null) of(name, size.toString(), modified.toString()) else of(name, size.toString(), modified.toString(), sha256)
}
