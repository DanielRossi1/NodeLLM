package nodellm.gateway

import java.io.File
import java.nio.file.Files
import java.util.UUID

/** Regression (determinism audit F03): a legacy journal directory without a retention manifest lists its ids in name order, not directory order. */
fun main() {
    val directory = Files.createTempDirectory(File("build/conversation-legacy-order").apply { mkdirs() }.toPath(), "legacy-").toFile()
    val names = (1..12).map { UUID.nameUUIDFromBytes("legacy-$it".toByteArray()).toString() }
    for (name in names.shuffled(java.util.Random(7))) File(directory, "$name.json").writeText("{}")
    val index = ConversationManifest(FileRecordStore(directory), ConversationFiles()).load()
    check(index.ids == names.sorted()) { "legacy ids must be sorted by file name: ${index.ids}" }
    println("Conversation legacy order checks passed: ${names.size} legacy journal ids listed in file-name order")
}
