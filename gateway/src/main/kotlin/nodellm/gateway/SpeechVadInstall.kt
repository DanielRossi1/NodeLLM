package nodellm.gateway

import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * The file operations that installing a VAD model needs. Gateway code decides what is copied and verified; an adapter performs
 * the I/O (the phone uses app-private storage, see nodellm.android.AndroidSpeechVad). Locations are opaque strings that only
 * the adapter interprets, and they are never sent to clients.
 */
interface SpeechVadStorage {
    /** Location of the installed model named [fileName]. */
    fun locate(fileName: String): String

    /** Size in bytes of the regular file at [location], or null when there is none. */
    fun size(location: String): Long?

    /** Opens the file at [location] for reading. Throws [IOException] when it cannot be read. */
    fun open(location: String): InputStream

    /** Writes [content] to a new temporary file beside [location] and returns its location. Throws [IOException] on failure. */
    fun stage(location: String, content: InputStream): String

    /** Atomically replaces [location] with the staged file [staged]. Throws [IOException] on failure. */
    fun promote(staged: String, location: String)

    /** Deletes [location] if present. Never throws. */
    fun discard(location: String)
}

/** Installs a packaged VAD model into storage once, and checks it against the pin. */
object SpeechVadInstall {
    /**
     * Returns [SpeechVadState.Ready] with the installed location. A file already there that matches the pin is kept; otherwise
     * [packaged] (null when the platform has no such asset) is staged, checked for size and SHA-256, and promoted into place,
     * so a partial or altered copy is never used.
     */
    fun install(pin: SpeechVadPin, storage: SpeechVadStorage, packaged: () -> InputStream?): SpeechVadState {
        val target = storage.locate(pin.file)
        if (matches(storage, target, pin)) return SpeechVadState.Ready(target)
        val source = try { packaged() } catch (_: IOException) { null }
            ?: return SpeechVadState.Missing(NOT_PACKAGED)
        return try {
            val staged = source.use { storage.stage(target, it) }
            try {
                if (!matches(storage, staged, pin)) return SpeechVadState.Missing(FAILED_CHECK)
                storage.promote(staged, target)
                SpeechVadState.Ready(target)
            } finally {
                storage.discard(staged)
            }
        } catch (_: IOException) {
            SpeechVadState.Missing(NOT_INSTALLED)
        }
    }

    /** True when the file at [location] has the pinned size and SHA-256. Unreadable files do not match. */
    fun matches(storage: SpeechVadStorage, location: String, pin: SpeechVadPin): Boolean {
        if (storage.size(location) != pin.size) return false
        return try { sha256(storage.open(location)) == pin.sha256 } catch (_: IOException) { false }
    }

    private fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        input.use { stream ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    const val NOT_PACKAGED = "The voice-activity model is not packaged in this build; speech runs without it."
    const val FAILED_CHECK = "The voice-activity model copy failed its size or SHA-256 check; speech runs without it."
    const val NOT_INSTALLED = "The voice-activity model could not be installed; speech runs without it."
}
