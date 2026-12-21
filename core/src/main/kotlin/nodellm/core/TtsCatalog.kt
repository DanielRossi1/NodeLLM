package nodellm.core

/**
 * The voice packages this app knows. Revisions, sizes and checksums were read from the Hugging Face API (tree and LFS object ids) and
 * confirmed against the files that were synthesised from on the development host (docs/tts-plan.md); nothing here is guessed.
 */
object TtsCatalog {
    /** Supertonic 3 int8 repackaged for sherpa-onnx; the weights license is OpenRAIL-M (the mirror's LICENSE file is the sample-code MIT license). */
    val SUPERTONIC_3_INT8 = TtsPackageManifest(
        id = "supertonic-3-int8", name = "Supertonic 3 (int8)", family = "supertonic",
        repository = "csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11", revision = "cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4",
        origin = "Supertone/supertonic-3", originRevision = "3cadd1ee6394adea1bd021217a0e650ede09a323",
        // The 31 language tags of the model card, Italian first because it is the default of this app.
        languages = listOf("it", "en", "ko", "ja", "ar", "bg", "cs", "da", "de", "el", "es", "et", "fi", "fr", "hi", "hr", "hu", "id", "lt", "lv",
            "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv", "tr", "uk", "vi"),
        defaultLanguage = "it", sampleRate = 44_100,
        voices = listOf("F1", "F2", "F3", "F4", "F5", "M1", "M2", "M3", "M4", "M5").mapIndexed { index, name -> TtsVoice(index, name) },
        files = listOf(
            TtsPackageFile("duration_predictor", "duration_predictor.int8.onnx", 3_700_147, "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db"),
            TtsPackageFile("text_encoder", "text_encoder.int8.onnx", 36_416_150, "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff"),
            TtsPackageFile("vector_estimator", "vector_estimator.int8.onnx", 78_400_833, "20cd86fa5c6effedfda0e7cffe5b0569ca401c440a0c3a1d72bf39286c0db3fd"),
            TtsPackageFile("vocoder", "vocoder.int8.onnx", 25_991_073, "e923d60f53f95eb1ce235f1dc33ec56d9c057823c96fa6f8acf98f32b0da6152"),
            TtsPackageFile("voice_style", "voice.bin", 517_168, "67d5209b0ee8ce6c74105ffbe12fe6a7628aea3b4ba2fcb308a4a67938a93ce8"),
            TtsPackageFile("unicode_indexer", "unicode_indexer.bin", 262_144, "8402ca48e5189a8950138580b0fff64db6f072f24ac07cd54ba8b2fbb9883b30"),
            TtsPackageFile("config", "tts.json", 8_253, "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09"),
        ),
        license = TtsLicense("openrail-m", "BigScience OpenRAIL-M", TtsLicenseNotices.OPENRAIL_M),
        syntheticNotice = TtsLicenseNotices.SYNTHETIC_AUDIO,
    ).validate()

    val packages: List<TtsPackageManifest> = listOf(SUPERTONIC_3_INT8)

    fun find(id: String): TtsPackageManifest? = packages.firstOrNull { it.id == id }
}

/** Notice texts shown before a voice package is downloaded. The restriction list is Attachment A of the model license, verbatim. */
object TtsLicenseNotices {
    const val SYNTHETIC_AUDIO = "Audio made with this voice is machine generated. Say so wherever you publish it. " +
        "Responses of the speech API carry the header X-Synthetic-Audio: true."

    val OPENRAIL_M = """
        This voice model is released under the BigScience OpenRAIL-M license. The license text is in Licenses and notices.
        You may use it for personal and commercial purposes under that license, and the use restrictions below travel with the model
        to anyone you give it to. By downloading it you agree not to use the model or derivatives of the model:

        (a) In any way that violates any applicable national, federal, state, local or international law or regulation;
        (b) For the purpose of exploiting, harming or attempting to exploit or harm minors in any way;
        (c) To generate or disseminate verifiably false information and/or content with the purpose of harming others;
        (d) To generate or disseminate personal identifiable information that can be used to harm an individual;
        (e) To generate or disseminate information and/or content (e.g. images, code, posts, articles), and place the information and/or content in any context (e.g. bot generating tweets) without expressly and intelligibly disclaiming that the information and/or content is machine generated;
        (f) To defame, disparage or otherwise harass others;
        (g) To impersonate or attempt to impersonate (e.g. deepfakes) others without their consent;
        (h) For fully automated decision making that adversely impacts an individual's legal rights or otherwise creates or modifies a binding, enforceable obligation;
        (i) For any use intended to or which has the effect of discriminating against or harming individuals or groups based on online or offline social behavior or known or predicted personal or personality characteristics;
        (j) To exploit any of the vulnerabilities of a specific group of persons based on their age, social, physical or mental characteristics, in order to materially distort the behavior of a person pertaining to that group in a manner that causes or is likely to cause that person or another person physical or psychological harm;
        (k) For any use intended to or which has the effect of discriminating against individuals or groups based on legally protected characteristics or categories;
        (l) To provide medical advice and medical results interpretation;
        (m) To generate or disseminate information for the purpose to be used for administration of justice, law enforcement, immigration or asylum processes, such as predicting an individual will commit fraud/crime commitment (e.g. by text profiling, drawing causal relationships between assertions made in documents, indiscriminate and arbitrarily-targeted use).
    """.trimIndent()
}
