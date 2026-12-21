package nodellm.gateway

/** SpeechLanguage.forModel, the one rule shared by the HTTP route, microphone_transcribe and dictation: explicit tag, auto, else profile; English-only never. */
fun main() {
    var profileReads = 0
    fun profile(value: String?): () -> String? = { profileReads++; value }

    // Explicit tags reduce to the primary subtag, lowercased; the explicit tag wins over the profile.
    check(SpeechLanguage.forModel("it-IT", true, profile("de")) == "it") { "an explicit regional tag becomes the engine's primary code" }
    check(SpeechLanguage.forModel("EN-us", true, profile(null)) == "en") { "the primary subtag is lowercased" }
    check(SpeechLanguage.forModel("fr", true, profile("de")) == "fr") { "a bare explicit code wins over the profile" }
    check(profileReads == 0) { "the profile is not read when the call names a language" }

    // No explicit tag: the profile preference, unchanged; null means automatic detection.
    check(SpeechLanguage.forModel(null, true, profile("de")) == "de") { "the profile applies when the call names none" }
    profileReads = 0
    check(SpeechLanguage.forModel(null, true, profile(null)) == null) { "no preference is automatic detection" }
    check(profileReads == 1) { "the profile is read once when it is needed" }

    // English-only models never receive a language, explicit or profile, and never read the profile.
    profileReads = 0
    check(SpeechLanguage.forModel("fr", false, profile("de")) == null) { "an explicit language is ignored by an English-only model" }
    check(SpeechLanguage.forModel(null, false, profile("de")) == null) { "the profile is ignored by an English-only model" }
    check(profileReads == 0) { "an English-only model does not read the profile" }

    // "auto" is an explicit request for detection: no language and the profile is not read.
    profileReads = 0
    check(SpeechLanguage.forModel("auto", true, profile("de")) == null) { "auto overrides the profile" }
    check(SpeechLanguage.forModel(" AUTO ", true, profile("de")) == null) { "auto is case and space insensitive" }
    check(profileReads == 0) { "auto does not read the profile" }

    // A blank value counts as omitted and uses the profile, as on the HTTP route.
    check(SpeechLanguage.forModel("", true, profile("de")) == "de") { "a blank value uses the profile" }
    check(SpeechLanguage.forModel("   ", true, profile(null)) == null) { "a blank value with no preference is automatic detection" }

    // The in-process voice turn (hands-free) uses the same rule: a code whisper accepts, the profile when the page names none, never silent detection when a preference exists.
    val master = nodellm.core.Identity("master", "phone", nodellm.core.Role.MASTER, setOf("inference:submit"))
    fun routes(preference: String?, multilingual: Boolean = true) = VoiceRoutes(null, null, { _, _ -> Reply.error(500, "X", "x") }, { preference }, { multilingual })
    check(routes(null).effectiveLanguage(master, "it-IT") == "it" && routes(null).effectiveLanguage(master, "EN") == "en") { "a regional or upper-case tag becomes its primary code" }
    check(routes("it").effectiveLanguage(master, null) == "it") { "hands-free without a page language uses the profile (Italian), not detection" }
    check(routes("it").effectiveLanguage(master, "") == "it") { "a blank page language uses the profile" }
    check(routes("it").effectiveLanguage(master, "auto") == null) { "an explicit auto still detects" }
    check(routes(null).effectiveLanguage(master, null) == null) { "no preference means detection" }
    check(routes("it", multilingual = false).effectiveLanguage(master, null) == null) { "an English-only model gets no language" }
    check(routes("it").effectiveLanguage(master, "it-IT")!!.matches(Regex("[a-z]{2,3}"))) { "the code matches the engine's own format" }

    // The profile's Automatic means the phone's language when the engine supports it, so short utterances are not left to detection.
    val automatic = com.google.gson.JsonObject().apply { addProperty(SpeechLanguage.PROFILE_KEY, SpeechLanguage.AUTOMATIC) }
    check(SpeechLanguage.preferred(automatic, "it_IT") == "it" && SpeechLanguage.preferred(automatic, "it-IT") == "it") { "Automatic follows the phone language" }
    check(SpeechLanguage.preferred(automatic, "ja") == null && SpeechLanguage.preferred(automatic, null) == null && SpeechLanguage.preferred(automatic) == null) { "an unsupported or unknown phone language means detection" }
    check(SpeechLanguage.preferred(automatic.deepCopy().apply { addProperty(SpeechLanguage.PROFILE_KEY, "de") }, "it") == "de") { "a chosen language wins over the phone's" }
    check(SpeechThreads.plan(0, 4) == 4 && SpeechThreads.plan(0, 8) == SpeechThreads.MAXIMUM && SpeechThreads.plan(0, 0) == 1 && SpeechThreads.plan(2, 8) == 2 && SpeechThreads.plan(9, 8) == SpeechThreads.MAXIMUM) { "speech threads: performance cores unless the master sets a count, capped" }

    // Requests may name any language the engine decodes (not only the UI set); unknown codes, empty primaries and non-codes are refused.
    check(SpeechLanguage.accepts("ja") && SpeechLanguage.accepts("JA-jp") && SpeechLanguage.accepts("yue") && SpeechLanguage.accepts("auto") && SpeechLanguage.accepts(null) && SpeechLanguage.accepts("  ")) { "engine languages, auto and omitted are accepted" }
    check(!SpeechLanguage.accepts("xx") && !SpeechLanguage.accepts("-x") && !SpeechLanguage.accepts("zzz")) { "unknown codes are refused" }
    check(WhisperLanguages.codes.containsAll(SpeechLanguage.codes - SpeechLanguage.AUTOMATIC)) { "the UI set is a subset of the engine set" }
    // The generated set matches the vendored whisper.cpp table (skipped when the source is not on this machine).
    generateSequence(java.io.File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }.map { java.io.File(it, ".tools/whisper.cpp/src/whisper.cpp") }.firstOrNull { it.isFile }?.let { source ->
        val text = source.readText()
        val start = text.indexOf("g_lang = {"); val end = text.indexOf("};", start)
        val table = Regex("""\{ "(\w+)",\s*\{\s*\d+,""").findAll(text.substring(start, end)).map { it.groupValues[1] }.toSet()
        check(table.size > 90 && table == WhisperLanguages.codes) { "WhisperLanguages differs from whisper.cpp g_lang: missing ${table - WhisperLanguages.codes}, extra ${WhisperLanguages.codes - table}" }
    }

    println("Speech language checks passed: primary subtag of explicit tags, auto as explicit detection, blank as omitted, profile fallback read lazily, English-only models ignore all")
}
