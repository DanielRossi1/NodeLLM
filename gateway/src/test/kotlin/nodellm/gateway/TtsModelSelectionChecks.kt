package nodellm.gateway

import nodellm.core.*
import java.io.File
import java.util.UUID

/** The master's voice selection (atomic record), the provider over the package store, and the idle-resident helper. */
fun main() {
    val root = File("build/tts-selection-checks").apply { deleteRecursively(); mkdirs() }
    val selection = TtsModelSelection(fileRecordStore(root))
    check(selection.current() == null) { "nothing is selected at first" }
    val id = UUID.randomUUID().toString()
    selection.select(TtsSelection(id, 4, 1.15f))
    check(selection.current() == TtsSelection(id, 4, 1.15f)) { "selection is stored" }
    check(selection.current()!!.quality == TtsQuality.STANDARD && TtsQuality.steps(TtsQuality.FAST) < TtsQuality.steps(TtsQuality.STANDARD) && TtsQuality.steps(TtsQuality.STANDARD) < TtsQuality.steps(TtsQuality.HIGH)) { "standard is the default; the levels order the steps" }
    selection.select(TtsSelection(id, 4, 1.15f, TtsQuality.HIGH)); check(selection.current()!!.quality == TtsQuality.HIGH && TtsQuality.steps("unknown") == 5) { "quality is stored; an unknown one reads as standard steps" }
    check(runCatching { selection.select(TtsSelection(id, 4, 1.15f, "ultra")) }.isFailure && selection.current()!!.quality == TtsQuality.HIGH) { "an unknown quality is refused" }
    selection.select(TtsSelection(id, 4, 1.15f))
    check(File(root, "tts-model.json").isFile && root.listFiles()!!.none { it.name.endsWith(".partial") }) { "atomic write leaves no partial" }

    // Refusals keep the previous value; unreadable or out-of-range stored values mean no selection and are never rewritten.
    for (bad in listOf(TtsSelection("nope", 0, 1f), TtsSelection(id, -1, 1f), TtsSelection(id, 300, 1f), TtsSelection(id, 0, 0.5f), TtsSelection(id, 0, 1.5f))) {
        check(runCatching { selection.select(bad) }.isFailure && selection.current() == TtsSelection(id, 4, 1.15f)) { "refused: $bad" }
    }
    File(root, "tts-model.json").writeText("""{"id":"$id","voice":2,"speed":9}""")
    check(selection.current() == null && File(root, "tts-model.json").readText().contains("9")) { "out-of-range speed is no selection and is not rewritten" }
    File(root, "tts-model.json").writeText("{broken")
    check(selection.current() == null)
    File(root, "tts-model.json").writeText("""{"id":"$id"}""")
    check(selection.current() == TtsSelection(id, TtsModelSelection.DEFAULT_VOICE, TtsModelSelection.DEFAULT_SPEED)) { "voice and speed default" }
    selection.select(null); check(selection.current() == null && !File(root, "tts-model.json").exists()); selection.select(null)

    // The provider: installed + selected = active; a removed package, a missing selection or an unknown voice fall back safely.
    val store = nodellm.android.fileTtsPackageStore(root)
    val provider: ActiveTtsModel = StoreActiveTtsModel({ store }, { selection })
    check(provider.current() == null)
    val install = store.begin()
    installFakeVoice(java.io.File(store.partialFolder(install)))
    store.commit(install, TtsCatalog.SUPERTONIC_3_INT8)
    selection.select(TtsSelection(UUID.randomUUID().toString(), 0, 1f))
    check(provider.current() == null) { "a selection of a package that is not installed is not active" }
    selection.select(TtsSelection(install, 6, 0.9f))
    val active = provider.current()!!
    check(active.id == install && active.voice == 6 && active.speed == 0.9f && active.displayName == "Supertonic 3 (int8)")
    check(active.path("vocoder") == File(root, "tts/$install/vocoder.int8.onnx").absolutePath && runCatching { active.path("nope") }.isFailure)
    check(File(active.path("config")).isFile)
    selection.select(TtsSelection(install, 200, 1f))
    check(TtsCatalog.SUPERTONIC_3_INT8.defaultVoiceId == 6 && TtsCatalog.SUPERTONIC_3_INT8.voices.single { it.id == 6 }.name == "M2") { "the catalog default is M2 (docs/speech.md)" }
    check(provider.current()!!.voice == TtsCatalog.SUPERTONIC_3_INT8.defaultVoiceId) { "an unknown voice falls back to the package default" }
    selection.select(TtsSelection(install, 0, 1f))
    check(provider.current()!!.voice == 0) { "a voice the master saved (F1) is never replaced by the default" }
    store.remove(install)
    check(provider.current() == null) { "a removed package is not active" }
    root.deleteRecursively()
    println("TtsModelSelectionChecks passed")
}
