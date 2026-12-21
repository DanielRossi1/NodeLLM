package nodellm.android

import nodellm.gateway.SpeechVadStorage
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** App-private file operations for the VAD model under [directory] (the phone's filesDir/stt). Locations are absolute paths. */
class AndroidSpeechVadStorage(private val directory: File) : SpeechVadStorage {
    override fun locate(fileName: String): String = File(directory, fileName).path

    override fun size(location: String): Long? = File(location).takeIf { it.isFile }?.length()

    override fun open(location: String): InputStream = File(location).inputStream()

    override fun stage(location: String, content: InputStream): String {
        val target = File(location)
        directory.mkdirs()
        val temp = File.createTempFile(target.name, ".part", directory)
        try {
            temp.outputStream().use { content.copyTo(it) }
        } catch (error: IOException) {
            temp.delete()
            throw error
        }
        return temp.path
    }

    override fun promote(staged: String, location: String) {
        Files.move(File(staged).toPath(), File(location).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    override fun discard(location: String) {
        File(location).delete()
    }
}
