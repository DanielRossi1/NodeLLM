package nodellm.android

import nodellm.core.AtomicWrite
import nodellm.core.PackageFiles
import nodellm.core.TtsCatalog
import nodellm.core.TtsPackageManifest
import nodellm.core.TtsPackageStore
import java.io.File

/** The java.io implementation of [PackageFiles], shared by the phone and the host JVM build. */
object JavaPackageFiles : PackageFiles {
    override fun isFile(path: String): Boolean = File(path).isFile
    override fun isDirectory(path: String): Boolean = File(path).isDirectory
    override fun exists(path: String): Boolean = File(path).exists()
    override fun length(path: String): Long = File(path).length()
    override fun children(path: String): List<String>? = File(path).list()?.toList()
    override fun makeFolders(path: String): Boolean = File(path).let { it.isDirectory || it.mkdirs() }
    override fun rename(from: String, to: String): Boolean = File(from).renameTo(File(to))
    override fun deleteRecursively(path: String): Boolean = File(path).deleteRecursively()
    override fun read(path: String, maximumBytes: Long): ByteArray? =
        File(path).takeIf { it.isFile && it.length() <= maximumBytes }?.let { runCatching { it.readBytes() }.getOrNull() }
    override fun writeAtomic(path: String, bytes: ByteArray, failure: String, partial: String) = AtomicWrite.write(File(path), bytes, failure, File(partial))
    override fun syncFolder(path: String) = AtomicWrite.syncDirectory(File(path))
}

/** The voice package store of [directory] on a local disk. */
fun fileTtsPackageStore(directory: File, known: (String) -> TtsPackageManifest? = TtsCatalog::find): TtsPackageStore =
    TtsPackageStore(JavaPackageFiles, directory.absolutePath, known)

/** The partial folder of the download [installId] as a local folder, for the downloader that writes its files. */
fun TtsPackageStore.partialDirectory(installId: String): File = File(partialFolder(installId))
