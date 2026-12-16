package nodellm.core

import java.time.ZonedDateTime

/** Per-turn hints: triggered by the latest user text and the tools offered this turn, language-independent, never in the prefix. */
fun main() {
    val web = setOf("web.search", "web.fetch")
    val url = "Leggi https://example.org/notizie e riassumi."
    check(TurnHints.of(url, web) == listOf("${TurnHints.URL_READ} ${TurnTail.LANGUAGE}")) { "a URL with web.fetch offered triggers the read hint" }
    check(TurnHints.of("Read http://example.org now", setOf("web.fetch")).contains("${TurnHints.URL_READ} ${TurnTail.LANGUAGE}")) { "English and http work the same" }
    check(TurnHints.of(url, setOf("web.search")).none { it.startsWith(TurnHints.URL_READ) }) { "no read hint without web.fetch" }
    check(TurnHints.of("No link here", web).isEmpty()) { "no hint for a text without URL and with web on" }
    check(TurnHints.of(url, emptySet()) == listOf("${TurnHints.WEB_OFF} ${TurnTail.LANGUAGE}")) { "a URL with web off gets only the off hint" }
    check(TurnHints.of("Ciao", setOf("skills.read", "user.ask")) == listOf("${TurnHints.WEB_OFF} ${TurnTail.LANGUAGE}")) { "web off is announced whenever neither web tool is offered" }
    check(TurnHints.of("Ciao", setOf("web.search")).isEmpty()) { "web.search alone keeps web on: no off hint" }
    val now = ZonedDateTime.parse("2026-12-14T09:05:00+01:00[Europe/Rome]")
    val tail = TurnTail.render(now, "medium", "", codeTools = false, hints = TurnHints.of(url, emptySet()))
    check(tail.contains(TurnHints.WEB_OFF) && tail.endsWith(TurnTail.LANGUAGE)) { "hints join the turn tail, which still ends with the language rule" }
    check(TurnTail.render(now, "medium", "", codeTools = false) == DeliberationGuidance.depth("medium") + "\n\n" + NowContext.turnNote(now)) { "no hints leave the tail unchanged" }
    println("Turn hint checks passed: URL and web-off hints trigger from the text and the offered tools, in any language")
}
