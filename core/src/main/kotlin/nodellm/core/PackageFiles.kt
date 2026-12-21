package nodellm.core

/**
 * Port for the folders of an installed package (a voice model): paths are plain strings, adapters decide how they reach a disk.
 * Every call reports failure by its result, never by an exception, except [writeAtomic], which fails like [AtomicWrite].
 */
interface PackageFiles {
    fun isFile(path: String): Boolean
    fun isDirectory(path: String): Boolean
    fun exists(path: String): Boolean

    /** Size of an existing file in bytes, or 0 when there is none. */
    fun length(path: String): Long

    /** Names directly inside the folder [path], or null when it is not a folder. */
    fun children(path: String): List<String>?

    /** Creates the folder and its parents; true when it exists afterwards. */
    fun makeFolders(path: String): Boolean

    /** Renames a folder; false when it could not be moved. */
    fun rename(from: String, to: String): Boolean

    /** Removes a file or a folder with everything in it; false when something is left. */
    fun deleteRecursively(path: String): Boolean

    /** The whole file when it is at most [maximumBytes] long, or null when it is missing, longer or unreadable. */
    fun read(path: String, maximumBytes: Long): ByteArray?

    /** Durable, atomic replacement of the file at [path] through the temporary file [partial]; [failure] is the message of a commit that cannot complete. */
    fun writeAtomic(path: String, bytes: ByteArray, failure: String, partial: String)

    /** Best-effort fsync of the folder [path] after a rename inside it. */
    fun syncFolder(path: String)
}

/** Joins path segments with the separator every supported platform accepts. */
object PackagePaths {
    fun join(parent: String, child: String): String = parent.trimEnd('/', '\\') + "/" + child
}
