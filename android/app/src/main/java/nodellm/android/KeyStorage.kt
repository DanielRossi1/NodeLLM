package nodellm.android

import android.content.Context
import android.util.AtomicFile
import com.google.gson.Gson
import nodellm.core.*
import java.io.File

/** App-private storage contains digests only, never API secrets or master identities. */
class KeyStorage(context: Context) {
    private companion object { const val MAX_STORED_BYTES = 2 * 1024 * 1024 }
    private val file = AtomicFile(File(context.filesDir, "user-keys.json"))
    private val gson = Gson()
    fun registry(): KeyRegistry {
        val records = if (file.baseFile.exists()) file.openRead().use { stream ->
            require(file.baseFile.length() <= MAX_STORED_BYTES) { "Key registry is too large" }
            gson.fromJson(stream.reader(), Array<KeyRecord>::class.java).toList()
        } else emptyList()
        return KeyRegistry(records) { candidate ->
            // Never write what the next start could not read: the registry keeps its old state when this refuses.
            val bytes = gson.toJson(candidate).toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_STORED_BYTES) { "Key storage is full: delete revoked keys from the archive." }
            val output = file.startWrite()
            try {
                output.write(bytes)
                file.finishWrite(output)
            } catch (error: Exception) { file.failWrite(output); throw error }
        }
    }
}
