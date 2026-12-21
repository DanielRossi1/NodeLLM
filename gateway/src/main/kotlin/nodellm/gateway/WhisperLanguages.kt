package nodellm.gateway

/**
 * Every language code the whisper.cpp engine decodes (its `g_lang` table, v1.9.6 pinned in tools/ci/pins.env), plus nothing else.
 * This is what a request may ask for; [SpeechLanguage.codes] is only the narrower set offered in the UI and the profile.
 * `WhisperLanguagesChecks` compares this set with the vendored source table when the source is present, so an engine update that
 * changes the table fails the check until this is regenerated.
 */
object WhisperLanguages {
    val codes: Set<String> = setOf(
    "af", "am", "ar", "as", "az", "ba", "be", "bg", "bn", "bo", "br", "bs",
    "ca", "cs", "cy", "da", "de", "el", "en", "es", "et", "eu", "fa", "fi",
    "fo", "fr", "gl", "gu", "ha", "haw", "he", "hi", "hr", "ht", "hu", "hy",
    "id", "is", "it", "ja", "jw", "ka", "kk", "km", "kn", "ko", "la", "lb",
    "ln", "lo", "lt", "lv", "mg", "mi", "mk", "ml", "mn", "mr", "ms", "mt",
    "my", "ne", "nl", "nn", "no", "oc", "pa", "pl", "ps", "pt", "ro", "ru",
    "sa", "sd", "si", "sk", "sl", "sn", "so", "sq", "sr", "su", "sv", "sw",
    "ta", "te", "tg", "th", "tk", "tl", "tr", "tt", "uk", "ur", "uz", "vi",
    "yi", "yo", "yue", "zh"
    )
}
