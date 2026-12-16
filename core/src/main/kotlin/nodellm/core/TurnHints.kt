package nodellm.core

/**
 * Per-turn hints from the latest user text and the tools offered this turn. They travel with the user turn only, never in the
 * stable system prefix, and each ends with the language rule like every tail piece. Triggers do not depend on the language.
 */
object TurnHints {
    const val URL_READ = "The latest message contains a URL: read it with web.fetch when that tool is offered."
    const val WEB_OFF = "Web search and page reading are off in this chat: say you cannot check live information when the answer needs it."
    private val URL = Regex("https?://\\S+", RegexOption.IGNORE_CASE)

    fun of(latestUserText: String, offered: Set<String>): List<String> = buildList {
        if (URL.containsMatchIn(latestUserText) && "web.fetch" in offered) add(URL_READ)
        if ("web.search" !in offered && "web.fetch" !in offered) add(WEB_OFF)
    }.map { "$it ${TurnTail.LANGUAGE}" }
}
