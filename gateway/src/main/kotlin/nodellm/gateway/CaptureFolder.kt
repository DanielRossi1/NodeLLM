package nodellm.gateway

import java.io.File
import java.util.UUID

/**
 * Short-lived private files for photos taken by another app: one empty file per capture, named by a random id, removed when the
 * capture is cancelled or after [lifetimeMillis]. [resolve] accepts only names this folder made, so a provider backed by it
 * can never reach another file.
 */
class CaptureFolder(root: File, private val clock: () -> Long = System::currentTimeMillis, val lifetimeMillis: Long = 900_000L) {
    private val root = root.absoluteFile

    /** A new empty file for the camera to write; stale files are removed first. */
    fun create(): File {
        check(root.isDirectory || root.mkdirs()) { "Could not create the capture folder." }
        purge()
        return File(root, "${UUID.randomUUID()}$EXTENSION").also { check(it.createNewFile()) { "Could not create the capture file." } }
    }

    /** The file called [name] when it is one of ours and still within its lifetime; otherwise null. */
    fun resolve(name: String?): File? {
        if (name == null || !NAME.matches(name)) return null
        val file = File(root, name)
        return file.takeIf { it.isFile && it.canonicalFile.parentFile == root.canonicalFile && clock() - it.lastModified() <= lifetimeMillis }
    }

    /** True when the camera left real bytes in [file]. */
    fun written(file: File) = file.isFile && file.length() > 0

    fun discard(file: File?) { if (file != null && NAME.matches(file.name)) file.delete() }

    fun purge() { root.listFiles()?.filter { clock() - it.lastModified() > lifetimeMillis }?.forEach { it.delete() } }

    companion object {
        const val EXTENSION = ".jpg"
        private val NAME = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.jpg")
    }
}
