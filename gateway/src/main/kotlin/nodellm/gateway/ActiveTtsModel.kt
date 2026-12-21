package nodellm.gateway

import nodellm.core.PackagePaths
import nodellm.core.TtsModelSelection
import nodellm.core.TtsPackageManifest
import nodellm.core.TtsPackageStore

/** A selected voice package: its installed [folder] (an absolute path), the master's [voice] and [speed]. */
data class ActiveTtsModelRef(val id: String, val manifest: TtsPackageManifest, val folder: String, val voice: Int, val speed: Float,
                           val quality: String = nodellm.core.TtsQuality.DEFAULT) {
    /** Absolute path of the installed file for [role]; throws when the manifest has no such role. */
    fun path(role: String): String = PackagePaths.join(folder, manifest.file(role)?.name ?: error("Voice package has no $role file"))
    val displayName: String get() = manifest.name
}

/** The master's active text-to-speech model, read by the synthesis chain. Reading it loads nothing and grants nothing. */
interface ActiveTtsModel {
    /** The selected package with its installed files, or null: nothing selected, the package is gone or incomplete. */
    fun current(): ActiveTtsModelRef?
}

/** [ActiveTtsModel] over the package store and the stored selection; both are read on each call, so a removed package is seen at once. */
class StoreActiveTtsModel(private val store: () -> TtsPackageStore, private val selection: () -> TtsModelSelection) : ActiveTtsModel {
    override fun current(): ActiveTtsModelRef? {
        val chosen = selection().current() ?: return null
        val installed = store().get(chosen.id) ?: return null
        val voice = chosen.voice.takeIf { selected -> installed.manifest.voices.any { it.id == selected } } ?: installed.manifest.defaultVoiceId
        return ActiveTtsModelRef(installed.id, installed.manifest, installed.folder, voice, chosen.speed, chosen.quality)
    }
}
