package nodellm.gateway

import nodellm.core.*

fun main() {
    val italian = VoiceTurnNote.text("it")
    check(italian.contains("The user spoke Italian; answer in Italian.")) { "language hint: $italian" }
    check(VoiceTurnNote.text("it-IT") == italian && VoiceTurnNote.text("IT") == italian) { "locale tags reduce to the primary code" }
    check(VoiceTurnNote.text("").contains("Answer in the language the user spoke") && !VoiceTurnNote.text("??").contains("??")) { "no usable code: generic rule" }
    check(VoiceTurnNote.text("xx").contains("language with code xx")) { "unknown code is still named" }
    check(italian.length < 220) { "small bound: ${italian.length}" }

    val messages = listOf(ChatMessage("user", "Ciao"))
    val typed = NativePrompt("", GenerationParameters())
    val spoken = NativePrompt("", GenerationParameters(turnNotes = italian))
    val typedBytes = typed.encode(messages).second
    val spokenBytes = spoken.encode(messages).second
    val typedText = typedBytes.last().toString(Charsets.UTF_8)
    val spokenText = spokenBytes.last().toString(Charsets.UTF_8)
    check(!typedText.contains("read aloud") && !typedText.contains("spoke")) { "a typed turn carries no spoken rule" }
    check(spokenText.contains("The user spoke Italian") && spokenText.contains("read aloud") && spokenText.contains("no markdown, no emoji")) { "a spoken short turn carries both: $spokenText" }
    check(typedBytes.first().contentEquals(spokenBytes.first())) { "the system message (stable prefix) is identical" }
    check(spokenText.length - typedText.length <= italian.length + 4) { "token cost bounded by the note" }
}
