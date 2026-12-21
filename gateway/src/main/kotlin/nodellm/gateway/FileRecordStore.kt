package nodellm.gateway

import java.io.File
import nodellm.core.AtomicWrite
import nodellm.core.RecordNames
import nodellm.core.RecordNamespaces
import nodellm.core.RecordStore

/** A record store over one folder (the model library folder for the speech selection). */
fun fileRecordStore(directory: File): RecordStore = FileRecordStore(directory)

/** Adapter: a namespace is a directory under the root; a record is a file in it, written by [AtomicWrite]. */
internal class FileRecordNamespaces(private val root: File) : RecordNamespaces {
    override fun names(): List<String> = root.listFiles()?.filter { it.isDirectory }?.map { it.name } ?: emptyList()
    override fun has(namespace: String): Boolean = directory(namespace).isDirectory
    override fun create(namespace: String): Boolean = directory(namespace).let { it.isDirectory || it.mkdirs() }
    override fun delete(namespace: String): Boolean = directory(namespace).deleteRecursively()
    override fun open(namespace: String): RecordStore = FileRecordStore(directory(namespace))
    private fun directory(namespace: String): File = root.resolve(RecordNames.checked(namespace))
}

internal class FileRecordStore(private val directory: File) : RecordStore {
    override fun create(): Boolean = directory.isDirectory || directory.mkdirs()
    override fun names(): List<String>? = directory.listFiles()?.map { it.name }
    override fun exists(name: String): Boolean = file(name).exists()
    override fun length(name: String): Long? = file(name).takeIf { it.isFile }?.length()
    override fun read(name: String): ByteArray? = file(name).takeIf { it.isFile }?.readBytes()
    override fun writeAtomic(name: String, bytes: ByteArray, failure: String, stage: (String) -> Unit) {
        AtomicWrite.write(file(name), bytes, failure, stage = stage)
    }
    override fun delete(name: String): Boolean = file(name).let { it.isFile && it.delete() }
    private fun file(name: String): File = directory.resolve(RecordNames.checked(name))
}

/** A conversation store whose records live under [root]; without a root, snapshots stay in memory. */
fun ConversationStore(root: File? = null): ConversationStore = ConversationStore(root, ConversationFiles())

internal fun ConversationStore(root: File?, files: ConversationFiles): ConversationStore =
    ConversationStore(root?.let(::FileRecordNamespaces), files)

/** A personal prompt library whose records live directly under [root]; without a root it stays in memory. */
fun PromptStore(root: File? = null): PromptStore = PromptStore(root?.let(::FileRecordStore))

/** Activity storage whose records live directly under [root]; without a root it stays in memory. */
fun ActivityStore(root: File? = null, now: () -> Long = System::currentTimeMillis): ActivityStore =
    ActivityStore(root?.let(::FileRecordStore), now)
