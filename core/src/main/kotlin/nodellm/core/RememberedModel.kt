package nodellm.core

/**
 * The model the master chose last. It survives an explicit unload, so a parked master request can load it again;
 * it is forgotten only when that model file is deleted. The key-value store is injected (SharedPreferences on the phone).
 */
class RememberedModel(private val store: Store) {
    interface Store {
        fun read(key: String): String?
        /** Null removes the key. Returns false when the write was not stored. */
        fun write(key: String, value: String?): Boolean
        /** Applies every entry together; a store with real transactions overrides this so a crash never leaves half of them. */
        fun writeAll(values: Map<String, String?>): Boolean = values.map { (key, value) -> write(key, value) }.all { it }
    }

    /** Stores [fileName] as the last chosen model; false when the store refused the write. */
    fun remember(fileName: String): Boolean = store.write(KEY, fileName)

    /** The remembered file name; a node upgraded from before this memory reads the earlier "model-file" key. */
    fun fileName(): String? = (store.read(KEY) ?: store.read(LEGACY_KEY))?.takeIf { it.isNotBlank() }

    /**
     * Remembers [model] as the text model to return to after an image model was loaded; image and speech models are never stored here.
     * Written only after its load succeeded. True when nothing was refused.
     */
    fun rememberText(model: LocalModel): Boolean = model.descriptor.isImageModel || model.descriptor.isSpeechModel || setText(model.fileName)

    /** The text memory as it is stored (null: none); a rollback of a refused load writes back the value it read before. */
    fun textFileName(): String? = store.read(TEXT_KEY)?.takeIf { it.isNotBlank() }

    /** Writes the text memory as it is (null clears it). */
    fun setText(fileName: String?): Boolean = store.write(TEXT_KEY, fileName)

    /** Forgets the memories that name [deletedFileName]; the others are kept. */
    fun forget(deletedFileName: String): Boolean {
        val values = buildMap<String, String?> {
            if (fileName() == deletedFileName) { put(KEY, null); put(LEGACY_KEY, null) }
            if (textFileName() == deletedFileName) put(TEXT_KEY, null)
        }
        return values.isEmpty() || store.writeAll(values)
    }

    /** The registered model a parked request should load: the remembered one while it is still registered. */
    fun target(registered: List<LocalModel>): LocalModel? = fileName()?.let { name -> registered.find { it.fileName == name } }

    /**
     * The registered text model to return to: the text memory first, then the last chosen model and the legacy key, each only
     * when it names a registered chat model. Image and speech models are never returned.
     */
    fun lastText(registered: List<LocalModel>): LocalModel? = listOf(textFileName(), fileName()).asSequence()
        .mapNotNull { name -> registered.find { it.fileName == name } }
        .firstOrNull { !it.descriptor.isImageModel && !it.descriptor.isSpeechModel }

    companion object {
        const val KEY = "last-model-file"
        const val LEGACY_KEY = "model-file"
        const val TEXT_KEY = "last-text-model-file"
    }
}
