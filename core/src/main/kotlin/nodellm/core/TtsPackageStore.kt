package nodellm.core

import java.util.UUID

/** A complete, installed voice package: [folder] (a path) holds every file of [manifest] at its expected size. */
data class InstalledTtsPackage(val id: String, val manifest: TtsPackageManifest, val createdAt: Long, val folder: String) {
    /** Path of the installed file for [role], or null when the manifest has no such role. */
    fun file(role: String): String? = manifest.file(role)?.let { PackagePaths.join(folder, it.name) }
}

/**
 * Voice packages on disk, beside the model library: `tts/<id>/` is a complete package, `tts/<id>.partial/` is one being downloaded and
 * is never listed. A package becomes visible by one directory rename after every file was verified and `package.json` was written
 * atomically, so a crash can leave a partial folder but never a half-installed package. Removal renames to `.deleting` first, so
 * an interrupted removal is finished or undone by [recover] on the next start.
 */
class TtsPackageStore(private val files: PackageFiles, directory: String, private val known: (String) -> TtsPackageManifest? = TtsCatalog::find) {
    private val root = PackagePaths.join(directory, ROOT)

    /** Folder of the package being downloaded as [installId]; created on demand by the downloader. */
    fun partialFolder(installId: String): String { requireId(installId); return PackagePaths.join(root, "$installId.partial") }

    /** Starts a fresh partial folder for [manifest] under a new install id and returns the id. */
    fun begin(): String = UUID.randomUUID().toString().also { check(partialFolder(it).let { f -> files.isDirectory(f) || files.makeFolders(f) }) { "Could not create the voice folder" } }

    /**
     * Writes `package.json` and publishes the folder. Every file must be present at its manifest size; checksums are verified by the
     * downloader before this call (the hash is stored for audit). Returns the installed package.
     */
    fun commit(installId: String, manifest: TtsPackageManifest, now: Long = System.currentTimeMillis()): InstalledTtsPackage {
        val partial = partialFolder(installId)
        manifest.files.forEach { file ->
            val item = PackagePaths.join(partial, file.name)
            check(files.isFile(item) && files.length(item) == file.bytes) { "Voice file ${file.name} is missing or has the wrong size" }
        }
        files.writeAtomic(PackagePaths.join(partial, MARKER), TtsPackageManifest.toJson(manifest).let { "{\"createdAt\":$now,\"manifest\":$it}" }.toByteArray(Charsets.UTF_8),
            "Could not save the voice package record", PackagePaths.join(partial, "$MARKER.partial"))
        val target = PackagePaths.join(root, installId)
        check(!files.exists(target) && files.rename(partial, target)) { "Could not publish the voice package" }
        files.syncFolder(root)
        return InstalledTtsPackage(installId, manifest, now, target)
    }

    /** Every complete package whose record matches a catalog entry and whose files are all present at the recorded size. */
    fun list(): List<InstalledTtsPackage> = (files.children(root) ?: emptyList()).filter { ID.matches(it) && files.isDirectory(PackagePaths.join(root, it)) }.mapNotNull { read(PackagePaths.join(root, it), it) }.sortedBy { it.createdAt }

    fun get(id: String): InstalledTtsPackage? = if (ID.matches(id)) read(PackagePaths.join(root, id), id) else null

    /** The installed package of catalog entry [manifestId], or null. */
    fun installed(manifestId: String): InstalledTtsPackage? = list().firstOrNull { it.manifest.id == manifestId }

    /** Removes an installed package. Rename first: a crash then leaves a `.deleting` folder that [recover] finishes. */
    fun remove(id: String) {
        require(ID.matches(id)) { "Invalid voice package id" }
        val folder = PackagePaths.join(root, id)
        require(files.isDirectory(folder)) { "Voice package unavailable" }
        val pending = PackagePaths.join(root, "$id.deleting")
        check(!files.exists(pending) && files.rename(folder, pending)) { "Could not prepare the removal of the voice package" }
        check(files.deleteRecursively(pending)) { "Could not delete the voice package files; check storage and retry" }
        files.syncFolder(root)
    }

    /** Finishes interrupted removals and discards partial folders other than [keep] (the one a journal still owns). */
    fun recover(keep: String? = null) {
        (files.children(root) ?: return).forEach { name ->
            if (name.endsWith(".deleting")) files.deleteRecursively(PackagePaths.join(root, name))
            else if (name.endsWith(".partial") && name != "$keep.partial") files.deleteRecursively(PackagePaths.join(root, name))
        }
    }

    /** Disk used by complete packages, for storage views. */
    fun bytes(): Long = list().sumOf { it.manifest.bytes }

    private fun read(folder: String, id: String): InstalledTtsPackage? = runCatching {
        val record = com.google.gson.JsonParser.parseString(files.read(PackagePaths.join(folder, MARKER), MAX_RECORD_BYTES)!!.also { require(it.isNotEmpty()) }.toString(Charsets.UTF_8)).asJsonObject
        val manifest = TtsPackageManifest.parse(record.get("manifest").toString())
        val catalogued = known(manifest.id) ?: return null
        require(catalogued.files == manifest.files && catalogued.revision == manifest.revision) { "Voice package does not match the catalog" }
        manifest.files.forEach { require(PackagePaths.join(folder, it.name).let { f -> files.isFile(f) && files.length(f) == it.bytes }) }
        InstalledTtsPackage(id, catalogued, record.get("createdAt").asLong, folder)
    }.getOrNull()

    private fun requireId(id: String) = require(ID.matches(id)) { "Invalid voice package id" }

    companion object {
        const val ROOT = "tts"
        const val MARKER = "package.json"
        private const val MAX_RECORD_BYTES = 65_536L
        val ID = Regex("[a-f0-9-]{36}")
    }
}
