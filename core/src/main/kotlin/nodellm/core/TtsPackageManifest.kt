package nodellm.core

import com.google.gson.Gson

/**
 * One file of a voice package. [role] names what the engine uses it for; [sha256] is the content hash the download is verified
 * against (the LFS object id for large files, the file's own hash for small git blobs); [path] is the path in the source repository.
 */
data class TtsPackageFile(val role: String, val path: String, val bytes: Long, val sha256: String) {
    /** Name of the file inside the installed package folder (the last path segment). */
    val name: String get() = path.substringAfterLast('/')
}

/** A selectable voice (speaker style) of a package. */
data class TtsVoice(val id: Int, val name: String)

/** License the master reads before a download. [notice] is shown in full; [id] and [name] identify the license text. */
data class TtsLicense(val id: String, val name: String, val notice: String)

/**
 * A downloadable voice package: the engine family, the pinned source revision and every file with size and checksum. Hub metadata cannot
 * identify such a package, so the catalog ([TtsCatalog]) is data the app ships. [family] selects the engine configuration.
 */
data class TtsPackageManifest(
    val id: String, val name: String, val family: String,
    val repository: String, val revision: String,
    /** The upstream repository this package was repackaged from, with its revision; informational, never downloaded. */
    val origin: String, val originRevision: String,
    val languages: List<String>, val defaultLanguage: String, val sampleRate: Int,
    val voices: List<TtsVoice>, val files: List<TtsPackageFile>,
    val license: TtsLicense, val syntheticNotice: String,
) {
    val bytes: Long get() = files.sumOf { it.bytes }

    fun file(role: String): TtsPackageFile? = files.firstOrNull { it.role == role }

    /**
     * The voice a new selection starts with: the family's chosen default ([DEFAULT_VOICE_NAMES], picked by the host sweep of docs/speech.md, "Choosing the default voice"),
     * else the first voice. Computed from the voice list, so manifests already stored on a phone get it too. A voice the master saved is never replaced by it.
     */
    val defaultVoiceId: Int get() = voices.firstOrNull { it.name == DEFAULT_VOICE_NAMES[family] }?.id ?: voices.first().id

    /** Throws IllegalArgumentException when the manifest could not be downloaded or verified safely. */
    fun validate(): TtsPackageManifest {
        require(id.matches(ID)) { "Voice package id is not valid" }
        require(family in FAMILIES) { "Unknown voice engine family" }
        require(repository.matches(REPOSITORY) && revision.matches(REVISION)) { "Voice package source is not a pinned repository revision" }
        require(files.isNotEmpty() && files.size <= MAX_FILES) { "A voice package needs between 1 and $MAX_FILES files" }
        require(files.map { it.name }.distinct().size == files.size && files.map { it.role }.distinct().size == files.size) { "Voice package files must be unique" }
        files.forEach {
            require(it.bytes in 1..MAX_FILE_BYTES) { "Voice package file size is out of range" }
            require(it.sha256.matches(SHA256)) { "Voice package file checksum is not a SHA-256" }
            require(it.path.length <= 400 && it.path.split('/').all { part -> part.isNotEmpty() && part !in setOf(".", "..") && '\\' !in part }) { "Voice package file path is not valid" }
            require(it.name.matches(FILE_NAME)) { "Voice package file name is not valid" }
        }
        require(languages.isNotEmpty() && defaultLanguage in languages && languages.all { it.matches(LANGUAGE) }) { "Voice package languages are not valid" }
        require(sampleRate in 8_000..96_000) { "Voice package sample rate is out of range" }
        require(voices.isNotEmpty() && voices.map { it.id }.distinct().size == voices.size && voices.all { it.id in 0..255 && it.name.isNotBlank() }) { "Voice list is not valid" }
        require(license.notice.isNotBlank() && syntheticNotice.isNotBlank()) { "License and machine-generated notices are required" }
        return this
    }

    companion object {
        val FAMILIES = setOf("supertonic")
        val DEFAULT_VOICE_NAMES = mapOf("supertonic" to "M2")
        const val MAX_FILES = 16
        const val MAX_FILE_BYTES = 2_000_000_000L
        private val ID = Regex("[a-z0-9][a-z0-9-]{0,63}")
        private val REPOSITORY = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,95}/[A-Za-z0-9][A-Za-z0-9_.-]{0,95}")
        private val REVISION = Regex("[a-f0-9]{40}")
        private val SHA256 = Regex("[a-f0-9]{64}")
        private val FILE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,95}")
        private val LANGUAGE = Regex("[a-z]{2,3}")
        private val gson = Gson()

        fun parse(json: String): TtsPackageManifest = gson.fromJson(json, TtsPackageManifest::class.java).validate()
        fun toJson(manifest: TtsPackageManifest): String = gson.toJson(manifest)
    }
}
