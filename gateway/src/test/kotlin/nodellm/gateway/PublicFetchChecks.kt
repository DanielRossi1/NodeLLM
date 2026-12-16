package nodellm.gateway

import java.io.IOException
import nodellm.core.ChatMessage
import nodellm.core.Identity
import nodellm.core.Role
import nodellm.core.Scopes

/** In-memory [PublicFetch] for host checks: answers from [answer] and records each requested URL. No socket is opened. */
class FakePublicFetch(private val answer: (String) -> PublicFetchResponse) : PublicFetch {
    val requested = mutableListOf<String>()
    override fun get(request: PublicFetchRequest): PublicFetchResponse {
        requested += request.url
        return answer(request.url)
    }
}

fun okPage(body: String, type: String = "application/json", url: String = "https://fake.example/") =
    PublicFetchResponse(url, 200, mapOf("content-type" to type), body.toByteArray())

/** Web tool result handling through the port: no sockets, so it runs on any host. */
fun main() {
    val html = "<html><body><main><h1>Title</h1><p>Actual contents &amp; more</p></main></body></html>"
    val page = FakePublicFetch { okPage(html, "text/html; charset=utf-8", it) }
    val read = PublicWeb(page).read("https://example.com/a", 0) { false }
    check(page.requested == listOf("https://example.com/a")) { page.requested.toString() }
    check("Title" in read.output && "Actual contents & more" in read.output) { read.output }
    check(read.sources.single()["url"] == "https://example.com/a" && read.metadata["contentTrusted"] == false) { read.metadata.toString() }
    check(read.metadata["paged"] == true && read.metadata["fetchedBytes"] == html.toByteArray().size) { read.metadata.toString() }

    val failing = FakePublicFetch { PublicFetchResponse(it, 503, emptyMap(), ByteArray(0)) }
    check(runCatching { PublicWeb(failing).read("https://example.com/a", 0) { false } }.exceptionOrNull()?.message == "Page unavailable (HTTP 503)")
    check(runCatching { PublicWeb(failing).searchLite("cat") { false } }.exceptionOrNull()?.message == "Search provider unavailable (HTTP 503). Try again later.")
    check(runCatching { PublicWeb(FakePublicFetch { okPage("PNG", "image/png") }).read("https://example.com/x.png", 0) { false } }
        .exceptionOrNull() is IllegalArgumentException) { "binary pages are refused as not readable text" }
    check(runCatching { PublicWeb(FakePublicFetch { okPage("<p>unexpected</p>", "text/html") }).searchLite("x") { false } }.isFailure) { "unknown search markup fails closed" }
    val refusing = FakePublicFetch { throw IllegalArgumentException("Private or reserved network destinations are unavailable") }
    check(runCatching { PublicWeb(refusing).read("https://172.16.0.1/", 0) { false } }.exceptionOrNull() is IllegalArgumentException) { "refusals keep their class" }

    val lite = "<a class='result-link' href='//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2F&amp;rut=abc'>Example &amp; source</a>" +
        "<td class='result-snippet'>Real <b>snippet</b></td>"
    val search = FakePublicFetch { okPage(lite, "text/html") }
    val found = PublicWeb(search).searchLite("red cat") { false }
    check(search.requested.single() == "https://lite.duckduckgo.com/lite/?q=red+cat") { search.requested.toString() }
    check(found.sources.single()["url"] == "https://example.com/" && "Real snippet" in found.output) { found.output }
    check(found.metadata["contentTrusted"] == false)
    val transcript = listOf(ChatMessage(role = "tool", content = found.output, toolCallId = "call-1", name = "web.search"))
    val trusted = FetchProvenance.trusted(emptySet(), transcript)
    check(FetchProvenance.autoFetchable("https://example.com/", trusted)) { "a URL returned by web.search is fetched without approval" }
    check(!FetchProvenance.autoFetchable("https://example.com/?chat=secret", trusted)) { "a URL the model built on its own still waits" }

    val identity = Identity("master", "native", Role.MASTER, Scopes.user)
    val images = FakePublicFetch { okPage("""{"results":[{"title":"Cat","foreign_landing_url":"https://example.org/cat","url":"https://example.org/cat.jpg","thumbnail":"https://example.org/cat-small.jpg"}]}""") }
    val image = WebImageSearchTool(images).execute(identity, mapOf("query" to "red cat", "count" to "2"), { false })
    check(images.requested.single() == "https://api.openverse.org/v1/images/?q=red+cat&page_size=2") { images.requested.toString() }
    check("[Cat](https://example.org/cat)" in image.output && "untrusted" in image.output) { image.output }
    check(image.sources.single()["url"] == "https://example.org/cat" && image.metadata["contentTrusted"] == false) { image.metadata.toString() }
    check(runCatching { WebImageSearchTool(FakePublicFetch { PublicFetchResponse(it, 500, emptyMap(), ByteArray(0)) })
        .execute(identity, mapOf("query" to "cat"), { false }) }.exceptionOrNull() is IllegalArgumentException) { "a provider error keeps its message class" }
    check(runCatching { WebImageSearchTool(FakePublicFetch { throw IOException("connection reset") })
        .execute(identity, mapOf("query" to "cat"), { false }) }.exceptionOrNull() is ToolUnavailable) { "a transport failure is tool-unavailable" }
    println("Public fetch port checks passed: web.fetch and web.search result handling, untrusted framing, search provenance and web.images run through a fake port without sockets")
}
