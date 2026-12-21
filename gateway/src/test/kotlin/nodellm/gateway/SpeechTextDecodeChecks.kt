package nodellm.gateway

/** Segment text decoding from the native UTF-8 bytes. No library or model needed. */
fun main() {
    fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    fun utf8(text: String) = text.toByteArray(Charsets.UTF_8)

    check(decodeSegmentTexts(emptyList()).isEmpty()) { "no segments give no text" }
    check(decodeSegmentTexts(listOf(ByteArray(0))) == listOf("")) { "an empty segment decodes to empty text" }

    // 4-byte sequence (emoji) and 2-byte sequence (accent) inside one segment decode whole.
    check(decodeSegmentTexts(listOf(utf8(" ok \uD83D\uDE00 caffè"))) == listOf(" ok \uD83D\uDE00 caffè")) { "emoji and accent in one segment" }

    // A code point split between two segments (whisper cuts at token edges) is carried, not replaced.
    check(decodeSegmentTexts(listOf(bytes(0xF0, 0x9F), bytes(0x98, 0x80))) == listOf("", "\uD83D\uDE00")) { "emoji split across segments" }
    check(decodeSegmentTexts(listOf(bytes(0xC3), bytes(0xA9))) == listOf("", "é")) { "accent split across segments" }
    check(decodeSegmentTexts(listOf(bytes(0x61, 0xF0, 0x9F), bytes(0x98, 0x80, 0x62))) == listOf("a", "\uD83D\uDE00b")) {
        "a split emoji after ASCII keeps the neighbouring text"
    }

    // A truncated sequence at the end of the text becomes U+FFFD and does not throw; the valid text before it stays.
    val truncated = decodeSegmentTexts(listOf(utf8(" hi"), bytes(0xF0, 0x9F, 0x98)))
    check(truncated.size == 2 && truncated[0] == " hi" && truncated[1].isNotEmpty() && truncated[1].all { it == '\uFFFD' }) {
        "truncated emoji at the end must become replacement characters, got $truncated"
    }
    check(decodeSegmentTexts(listOf(bytes(0xC3))) == listOf("\uFFFD")) { "lone lead byte at the end" }

    // A stray continuation byte is malformed and becomes U+FFFD in place.
    check(decodeSegmentTexts(listOf(bytes(0x61, 0x80, 0x62))).single() == "a\uFFFDb") { "stray continuation byte" }

    // Every segment keeps its own position when a middle one is empty.
    check(decodeSegmentTexts(listOf(utf8("one"), ByteArray(0), utf8("two"))) == listOf("one", "", "two")) { "order and empty middle segment" }

    println("Speech text decode checks passed: emoji, accents, split code points across segments, truncated tail, stray bytes")
}
