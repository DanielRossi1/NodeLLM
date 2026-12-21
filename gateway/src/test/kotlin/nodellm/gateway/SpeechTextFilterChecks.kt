package nodellm.gateway

/** Pure checks for the post-decoding filter and the decoding and VAD settings (no native library needed). */
fun main() {
    fun seg(text: String, noSpeech: Float = 0.05f) = SpeechSegment(text, noSpeech)

    // Stock phrases on silence: the whole utterance is one hallucinated segment, dropped whatever its no-speech value.
    check(SpeechTextFilter.clean(listOf(seg(" Sottotitoli creati dalla comunità Amara.org", 0.1f))) == "")
    check(SpeechTextFilter.clean(listOf(seg(" Thank you for watching!"))) == "")
    check(SpeechTextFilter.clean(listOf(seg(" Grazie per la visione."))) == "")
    check(SpeechTextFilter.clean(listOf(seg(" Sottotitoli a cura di QTSS"))) == "")
    // The same phrase as one segment of a longer utterance is dropped when the model doubts it is speech.
    check(SpeechTextFilter.clean(listOf(seg(" Ask not what your country can do for you."), seg(" Thank you for watching.", 0.8f))) == "Ask not what your country can do for you.")
    // A phrase in a segment that the model believes is speech is kept.
    check(SpeechTextFilter.clean(listOf(seg(" Ask not."), seg(" Thank you for watching.", 0.1f))) == "Ask not. Thank you for watching.")
    // Ordinary speech that merely contains a common word is never touched.
    check(SpeechTextFilter.clean(listOf(seg(" Thank you."))) == "Thank you.")
    check(SpeechTextFilter.clean(listOf(seg(" Grazie mille per la visione del tuo progetto."))) == "Grazie mille per la visione del tuo progetto.")
    // Silence and empty input give no text.
    check(SpeechTextFilter.clean(emptyList()) == "")
    check(SpeechTextFilter.clean(listOf(seg("   "))) == "")

    // Repetition loops: a word repeated more than MAX_REPEATS times in a row is cut to MAX_REPEATS.
    check(SpeechTextFilter.collapseRepeats("no no no no no no no") == "no no no")
    check(SpeechTextFilter.collapseRepeats("I will go, I will go, I will go, I will go, I will go.") == "I will go, I will go, I will go,")
    check(SpeechTextFilter.collapseRepeats("a b c d e f g h i j") == "a b c d e f g h i j")
    // Repeats at the limit are kept; punctuation does not hide a repeat.
    check(SpeechTextFilter.collapseRepeats("ciao ciao ciao") == "ciao ciao ciao")
    check(SpeechTextFilter.collapseRepeats("ok. ok, ok! ok? ok ok") == "ok. ok, ok!")
    check(SpeechTextFilter.collapseRepeats("") == "")
    // Only the dropped words go: line breaks, tabs and multiple spaces around the kept words stay as the engine wrote them.
    check(SpeechTextFilter.collapseRepeats("primo\npara\n\nsi si si si\tfine") == "primo\npara\n\nsi si si\tfine") { "whitespace is preserved" }
    check(SpeechTextFilter.collapseRepeats("ciao  ciao  ciao  ciao  fine") == "ciao  ciao  ciao  fine") { "repeated spaces are kept" }
    check(SpeechTextFilter.collapseRepeats("  ok ok ok ok\n") == "ok ok ok") { "outer whitespace is not part of the words" }

    // Settings: documented defaults and validation.
    check(SpeechVad().let { it.threshold == 0.5f && it.minSpeechMs == 250 && it.minSilenceMs == 300 && it.speechPadMs == 200 && it.maxSpeechSeconds == 28f })
    check(SpeechDecoding().let { it.beamSize == SpeechTuning.GREEDY_BEAM && it.vadModelPath == null })
    check(runCatching { SpeechDecoding(beamSize = 0) }.isFailure && runCatching { SpeechDecoding(beamSize = SpeechTuning.MAX_BEAM + 1) }.isFailure)
    check(runCatching { SpeechVad(threshold = 1.5f) }.isFailure && runCatching { SpeechVad(maxSpeechSeconds = 0f) }.isFailure)
    println("SpeechTextFilter checks passed")
}

private fun check(condition: Boolean) {
    if (!condition) throw AssertionError("SpeechTextFilter check failed")
}
