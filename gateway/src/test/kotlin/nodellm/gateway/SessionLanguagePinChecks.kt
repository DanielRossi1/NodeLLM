package nodellm.gateway

/** Language stickiness per speech session: explicit or locale wins, detection is pinned once on the first long utterance. */
fun main() {
    fun done(text: String, language: String) = Transcription(text, language, 0, 0)
    val long = SessionLanguagePin.MINIMUM_DETECTION_MS
    val speech = "una frase abbastanza lunga"

    // A supported phone locale (the preference) is used as is: nothing is learned, nothing is pinned.
    SessionLanguagePin().let { pin ->
        val choice = pin.choose(null, true) { "it" }
        check(choice.language == "it") { "the supported locale is the language" }
        choice.observe(done(speech, "el"), long)
        check(pin.pinnedLanguage() == null && pin.choose(null, true) { "it" }.language == "it") { "a locale session never pins a detection" }
    }
    // An explicit request or setting always wins over a pin; a pin never overrides it.
    SessionLanguagePin().let { pin ->
        check(pin.choose("de-DE", true) { "it" }.language == "de") { "the request names the language" }
        check(pin.choose(null, true) { "fr" }.language == "fr") { "the setting is the language" }
    }
    // Unsupported locale: the first long utterance is detected and pinned; later utterances use the pin, short ones included.
    SessionLanguagePin().let { pin ->
        val first = pin.choose(null, true) { null }
        check(first.language == null) { "the first utterance is detected" }
        first.observe(done(speech, "pt"), long)
        check(pin.pinnedLanguage() == "pt") { "a long first utterance pins its detected language" }
        check(pin.choose(null, true) { null }.language == "pt") { "the next utterance uses the pin" }
        pin.choose(null, true) { null }.observe(done(speech, "el"), long * 5)
        check(pin.pinnedLanguage() == "pt") { "the pin is not replaced by later detections" }
        check(pin.choose("auto", true) { null }.language == null && pin.pinnedLanguage() == "pt") { "an explicit auto detects that utterance and keeps the pin" }
        // The setting changed to an explicit language: the pin is dropped, and Automatic again detects anew.
        check(pin.choose(null, true) { "en" }.language == "en" && pin.pinnedLanguage() == null) { "an explicit setting clears the pin" }
        val again = pin.choose(null, true) { null }
        check(again.language == null) { "Automatic after the change detects again" }
        again.observe(done(speech, "fr"), long)
        check(pin.pinnedLanguage() == "fr") { "re-detected and pinned" }
    }
    // A short first utterance, an empty or tiny transcript, or an unknown code is not a basis: detection stays open.
    SessionLanguagePin().let { pin ->
        pin.choose(null, true) { null }.observe(done(speech, "pt"), long - 1)
        check(pin.pinnedLanguage() == null) { "an utterance under the threshold does not pin" }
        pin.choose(null, true) { null }.observe(done("ok", "pt"), long * 2)
        pin.choose(null, true) { null }.observe(done("   ", "pt"), long * 2)
        check(pin.pinnedLanguage() == null) { "a tiny transcript does not pin" }
        pin.choose(null, true) { null }.observe(done(speech, ""), long)
        pin.choose(null, true) { null }.observe(done(speech, "xx"), long)
        check(pin.pinnedLanguage() == null) { "no or unknown detected code does not pin" }
        pin.choose(null, true) { null }.observe(done(speech, "it"), long)
        check(pin.pinnedLanguage() == "it") { "the first long utterance pins afterwards" }
    }
    // English-only models never get a language and never pin.
    SessionLanguagePin().let { pin ->
        val choice = pin.choose(null, false) { "it" }
        choice.observe(done(speech, "it"), long * 2)
        check(choice.language == null && pin.pinnedLanguage() == null) { "an English-only model is untouched" }
    }

    // Sessions: keyed by user and id; a new id starts fresh; no id means no session; ids are validated and the registry is bounded.
    val sessions = SpeechLanguageSessions(capacity = 2)
    fun pinFor(user: String, session: String?) = sessions.choose(user, session, null, true) { null }
    pinFor("u", "s1").observe(done(speech, "pt"), long)
    check(pinFor("u", "s1").language == "pt") { "the same session keeps the pin" }
    check(pinFor("u", "s2").language == null) { "a new session starts without a pin" }
    check(pinFor("v", "s1").language == null) { "another user's session is separate" }
    pinFor("u", null).observe(done(speech, "pt"), long)
    check(pinFor("u", null).language == null && pinFor("u", "bad id!").language == null) { "no or malformed session id never pins" }
    check(sessions.choose("u", "s1", "it", true) { null }.language == "it") { "an explicit request wins inside a session" }
    check(SpeechLanguageSessions.id(" abc-1.2_x ") == "abc-1.2_x" && SpeechLanguageSessions.id("a".repeat(65)) == null && SpeechLanguageSessions.id("") == null) { "session id validation" }
    pinFor("u", "s3"); pinFor("u", "s4")
    check(pinFor("u", "s1").language == null) { "the least recently used session was dropped, so it detects again" }

    // The bound is per user: another user opening many sessions never evicts this user's pin.
    pinFor("w", "keep").observe(done(speech, "pt"), long)
    repeat(40) { pinFor("x", "flood-$it") }
    check(pinFor("w", "keep").language == "pt") { "one user's sessions cannot evict another user's pin" }
    SpeechLanguageSessions(capacity = 16).let { wide ->
        wide.choose("y", "first", null, true) { null }.observe(done(speech, "pt"), long)
        repeat(15) { wide.choose("y", "s$it", null, true) { null } }
        check(wide.choose("y", "first", null, true) { null }.language == "pt") { "a user keeps up to the per-user capacity" }
    }

    // The dictation start message carries the optional session.
    check(DictationProtocol.parse("""{"type":"dictation.start","session":"abc-1"}""") == DictationCommand.Start(null, "abc-1")) { "dictation.start session" }
    check(DictationProtocol.parse("""{"type":"dictation.start"}""") == DictationCommand.Start(null, null)) { "session is optional" }
    for (bad in listOf("""{"type":"dictation.start","session":5}""", """{"type":"dictation.start","session":"a b"}""")) {
        check(runCatching { DictationProtocol.parse(bad) }.isFailure) { "refused: $bad" }
    }
    println("SessionLanguagePin checks passed")
}
