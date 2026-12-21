package nodellm.gateway

import com.google.gson.JsonParser

private fun refusedCommand(text: String?) = runCatching { DictationProtocol.parse(text) }.exceptionOrNull() is IllegalArgumentException

fun main() {
    // Commands: the four page messages, with an optional language tag.
    check(DictationProtocol.parse("""{"type":"dictation.query"}""") == DictationCommand.Query)
    check(DictationProtocol.parse("""{"type":"dictation.start"}""") == DictationCommand.Start(null))
    check(DictationProtocol.parse("""{"type":"dictation.start","language":"it-IT"}""") == DictationCommand.Start("it-IT"))
    check(DictationProtocol.parse("""{"type":"dictation.start","language":null}""") == DictationCommand.Start(null))
    check(DictationProtocol.parse("""{"type":"dictation.stop"}""") == DictationCommand.Stop)
    check(DictationProtocol.parse("""{"type":"dictation.cancel"}""") == DictationCommand.Cancel)

    // Refused: not JSON, not an object, not a dictation type (hands-free is parsed by its own protocol), unknown dictation type,
    // a non-string type, a language that is not a tag or not a string, and an oversized message.
    for (bad in listOf(null, "", "nope", "[]", """{"type":"handsfree.stop"}""", """{"type":"dictation"}""", """{"type":"dictation.pause"}""",
        """{"type":5}""", """{"type":"dictation.start","language":5}""", """{"type":"dictation.start","language":"IT-<"}""",
        """{"type":"dictation.start","language":"english words"}""", """{"type":"dictation.start","language":"${"x".repeat(20)}"}""",
        """{"type":"dictation.stop","text":"${"y".repeat(5_000)}"}""", "{\"type\":\"dictation.cancel\",\"a\":'x'}"))
        check(refusedCommand(bad)) { "must be refused: ${bad?.take(60)}" }
    // The hands-free protocol refuses dictation types, so the port can route each message to one protocol only.
    check(runCatching { HandsFreeProtocol.parse("""{"type":"dictation.start"}""") }.exceptionOrNull() is IllegalArgumentException)

    // Outgoing messages: exact keys and types the page relies on.
    val capable = JsonParser.parseString(DictationProtocol.capabilityMessage(true, null, 60_000L)).asJsonObject
    check(capable.keySet() == setOf("type", "available", "maxMs") && capable["type"].asString == "dictation.capability" && capable["available"].asBoolean)
    check(capable["maxMs"].asLong == DictationSession.MAXIMUM_SECONDS * 1000L) { "the cap is the session's recording cap: $capable" }
    val missing = JsonParser.parseString(DictationProtocol.capabilityMessage(false, DictationCode.STT_UNAVAILABLE, 60_000L)).asJsonObject
    check(!missing["available"].asBoolean && missing["reason"].asString == "STT_UNAVAILABLE" && missing["maxMs"].asLong == 60_000L) { "$missing" }
    check(JsonParser.parseString(DictationProtocol.capabilityMessage(false, DictationCode.STT_UNAVAILABLE, 60_000L, "Speech-to-text is unavailable on this device", "ENGINE_UNAVAILABLE")).asJsonObject.also { check(it["code"].asString == "ENGINE_UNAVAILABLE") }["detail"].asString.startsWith("Speech-to-text")) { "the node reason rides along" }
    check(runCatching { DictationProtocol.capabilityMessage(true, null, 0L) }.isFailure) { "a zero cap is never announced" }
    val level = JsonParser.parseString(DictationProtocol.levelMessage(-42.5)).asJsonObject
    check(level.keySet() == setOf("type", "dbfs") && level["type"].asString == "dictation.level" && level["dbfs"].asDouble == -42.5) { "$level" }
    check(runCatching { DictationProtocol.levelMessage(Double.NEGATIVE_INFINITY) }.isFailure) { "a non-finite level is never encoded" }
    val text = "Dice \"ciao\"\nriga due \\ àè"
    val transcript = JsonParser.parseString(DictationProtocol.transcriptMessage(text)).asJsonObject
    check(transcript.keySet() == setOf("type", "text") && transcript["type"].asString == "dictation.transcript" && transcript["text"].asString == text) { "text survives encoding" }
    val error = JsonParser.parseString(DictationProtocol.errorMessage(DictationCode.MIC_BUSY, "Busy.")).asJsonObject
    check(error.keySet() == setOf("type", "code", "message") && error["type"].asString == "dictation.error" && error["code"].asString == "MIC_BUSY" && error["message"].asString == "Busy.")
    // Every code on the wire is one of the contract's six.
    check(DictationCode.entries.map { it.wire }.toSet() == setOf("PERMISSION_DENIED", "MIC_MUTED", "MIC_BUSY", "MIC_FAILED", "NO_SPEECH", "NO_MODEL", "STARTING", "STT_UNAVAILABLE", "QUEUE_REFUSED", "TIMEOUT", "TRANSCRIPTION_FAILED", "NOT_VISIBLE"))

    println("DictationProtocolChecks OK")
}
