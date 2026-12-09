package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.ContextWindow

/** Result size follows the free context; a cut result says how to continue; a web page is re-paged with an exact nextOffset. */
fun main() {
    fun window(size: Int, prompt: Int, reserved: Int) = ContextWindow(size, prompt, prompt, reserved, 0, 0)
    check(ToolTruncation.budget(null) == ToolText.MODEL_CHARACTERS) { "unknown window budget" }
    check(ToolTruncation.budget(window(1_000, 500, 200)) == ToolTruncation.MIN_CHARACTERS) { "small context not at the minimum" }
    check(ToolTruncation.budget(window(8_192, 2_000, 1_000)) == 5_192 * 3 / 4) { "quarter of the free context" }
    check(ToolTruncation.budget(window(200_000, 1_000, 1_000)) == ToolTruncation.MAX_CHARACTERS) { "large context not at the 32 KiB maximum" }

    val short = "small result"
    check(ToolTruncation.modelText("web.search", short, 2_000) == short) { "result within the limit changed" }

    // A long search result keeps its start and end within the limit, and names the way to read fewer results.
    val long = "a".repeat(5_000) + "END"
    val cut = ToolTruncation.modelText("web.search", long, 2_000)
    check(cut.length <= 2_000 && cut.startsWith("aaaa") && cut.endsWith("END")) { "cut shape: ${cut.length}" }
    check("[output truncated:" in cut && "Narrow the query" in cut) { "search marker" }

    // A page longer than the budget is re-paged: the JSON stays valid, within the limit, and nextOffset points at the text not shown.
    val content = (1..2_000).joinToString(" ") { "word$it" }
    val page = ToolText.page(content, 0, content.length, mapOf("url" to "https://example.com/"))
    check(page.length <= ToolText.MODEL_CHARACTERS && page.contains("\"nextOffset\"")) { "page fixture" }
    val small = ToolTruncation.modelText("web.fetch", page, 2_000)
    val json = JsonParser.parseString(small).asJsonObject
    val shown = json.get("text").asString
    check(small.length <= 2_000 && json.get("url").asString == "https://example.com/") { "re-paged page: ${small.length}" }
    check(json.get("nextOffset").asInt == json.get("offset").asInt + shown.length && shown.isNotEmpty()) { "nextOffset not exact" }
    check(content.startsWith(shown)) { "shown text is not the page start" }

    // A fetch result that is not a page falls back to the generic cut with the fetch continuation.
    val notPage = ToolTruncation.modelText("web.fetch", "x".repeat(5_000), 2_000)
    check(notPage.length <= 2_000 && "web.fetch with a smaller offset" in notPage) { "fetch fallback marker" }
    println("ToolTruncationChecks passed")
}
