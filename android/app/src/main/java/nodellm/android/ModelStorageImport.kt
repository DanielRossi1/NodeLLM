package nodellm.android

import android.net.Uri
import android.util.AtomicFile
import nodellm.core.ModelFiles
import java.io.File
import java.util.UUID

/** Copies a picked GGUF into the model directory atomically, registers it and loads it; a failed copy leaves no file behind.
 *  A vision projector (read from its header) is only registered: it is associated with a model by the master, never loaded alone. */
fun ModelStorage.import(uri: Uri, name: String) = synchronized(this) {
    node.operations.requireIdle(insideModelTask = true)
    check(directory.exists() || directory.mkdirs())
    val candidate = File(directory, "model-${UUID.randomUUID()}.gguf")
    val atomic = AtomicFile(candidate)
    val output = atomic.startWrite()
    try {
        node.context.contentResolver.openInputStream(uri).use { input ->
            require(input != null) { "File could not be read" }
            ModelFiles.copyGguf(input, output, node.maximumModelBytes())
        }
        atomic.finishWrite(output)
    } catch (error: Exception) {
        // Measured before the partial copy is discarded, while the disk is still full.
        val usable = runCatching { directory.usableSpace }.getOrNull(); atomic.failWrite(output); throw DownloadMessages.importFailure(error, usable)
    }
    var registered = false
    try {
        val entry = registry.register(candidate, name); registered = true
        if (!entry.descriptor.isProjector) load(entry.id)
    } finally { if (!registered) candidate.delete() }
}
