package nodellm.gateway

/** Unique host-owned scratch data; never an application workspace or a device directory. */
internal object WorkspaceStorageFixture {
    val root: java.io.File = java.nio.file.Files.createTempDirectory("workspace-integrity-").toFile()
}
