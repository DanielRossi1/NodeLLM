package nodellm.android

import nodellm.core.PrefixSignature
import java.io.File

/**
 * Signature files of the prefix cache, one per model and kind: "<tag>.<kind>.signature". At most [KEPT] per model are
 * kept (the newest); a file in the earlier single-file form "<tag>.signature" is not read and is removed by [prune].
 */
internal object PrefixSignatureFiles {
    const val KEPT = 3

    fun file(directory: File, tag: String, kind: String): File = File(directory, "$tag.$kind.signature")

    /** The only signature a warm-up may replay: the plain chat kind. Work kinds never prefix a chat turn. */
    fun chatFile(directory: File, tag: String): File? = file(directory, tag, PrefixSignature.CHAT).takeIf { it.isFile }

    /** Signature files of [tag], most recently written first. */
    fun listed(directory: File, tag: String): List<File> = directory.listFiles { file ->
        file.isFile && file.name.startsWith("$tag.") && file.name.endsWith(".signature") && file.name != "$tag.signature" }
        .orEmpty().sortedByDescending { it.lastModified() }

    /** The Work signatures of [tag] that decode, newest first; damaged or chat files are skipped without a log (host-testable). */
    fun workSignatures(directory: File, tag: String): List<PrefixSignature> = listed(directory, tag).mapNotNull { file ->
        runCatching { PrefixSignature.decode(file.readText()) }.getOrNull()
    }.filter { PrefixSignature.kindOf(it.tools, it.builtinTools, it.externalServers) != PrefixSignature.CHAT }

    /** Deletes any old single-file form, then every signature of [tag] beyond the [KEPT] newest. */
    fun prune(directory: File, tag: String) {
        File(directory, "$tag.signature").takeIf { it.isFile }?.delete()
        listed(directory, tag).drop(KEPT).forEach { it.delete() }
    }
}
