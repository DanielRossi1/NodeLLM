package nodellm.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * The single durable-write path: temporary file, fsync, atomic rename, fsync of the parent directory.
 * Without the last step a power loss can undo a rename that already returned.
 */
object AtomicWrite {
    /** [stage] is told "write", "sync", "rename" and "committed" so tests can inject I/O failures. */
    fun write(
        target: File, bytes: ByteArray, failure: String,
        partial: File = File(target.absoluteFile.parentFile, "${target.name}.partial"),
        durable: Boolean = true, stage: (String) -> Unit = {}
    ) {
        try {
            stage("write")
            FileOutputStream(partial).use { it.write(bytes); stage("sync"); if (durable) it.fd.sync() }
            commit(partial, target, failure, durable, stage)
        } catch (error: Throwable) { partial.delete(); throw error }
    }

    /** Renames an already written and synced [partial] over [target]; the partial is left in place on failure. */
    fun commit(partial: File, target: File, failure: String, durable: Boolean = true, stage: (String) -> Unit = {}) {
        stage("rename")
        try { Files.move(partial.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
        catch (error: IOException) { throw IllegalStateException(failure, error) }
        if (durable) syncDirectory(target.absoluteFile.parentFile)
        stage("committed")
    }

    /** Best effort: filesystems and platforms that cannot open or fsync a directory keep the atomic rename only. */
    fun syncDirectory(directory: File) {
        try { FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) } }
        catch (_: IOException) { /* directory fsync unsupported here: documented no-op */ }
        catch (_: UnsupportedOperationException) { /* same */ }
    }
}
