package nodellm.host

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

object AtomicFiles {
    fun write(path: Path, contents: String, private: Boolean = false) {
        Files.createDirectories(path.parent)
        val temporary = Files.createTempFile(path.parent, ".pending-", ".tmp")
        try {
            if (private) {
                check(Files.getFileStore(temporary).supportsFileAttributeView("posix")) {
                    "Private development key requires POSIX permissions"
                }
                Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"))
            }
            Files.write(temporary, contents.toByteArray(Charsets.UTF_8))
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } finally { Files.deleteIfExists(temporary) }
    }
}
