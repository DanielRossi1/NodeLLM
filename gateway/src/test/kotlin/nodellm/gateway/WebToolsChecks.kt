package nodellm.gateway

import java.io.ByteArrayInputStream
import java.net.InetAddress

fun main() {
    for(value in listOf("127.0.0.1","10.0.0.1","192.168.0.1","169.254.169.254","100.64.0.1","0.0.0.0","224.0.0.1","192.0.2.1","198.51.100.1","203.0.113.1","::1","fc00::1","fe80::1","2001:db8::1","::ffff:127.0.0.1"))check(!PublicHttps.publicAddress(InetAddress.getByName(value))) { value }
    check(PublicHttps.publicAddress(InetAddress.getByName("1.1.1.1")))
    check(PublicHttps.publicAddress(InetAddress.getByName("2606:4700:4700::1111")))
    for(url in listOf("file:///etc/passwd","http://example.com","https://user:password@example.com","https://example.com:8080/","https://example.com/\r\nx","https://example.com/\\foo"))check(runCatching { PublicHttps.validate(url) }.isFailure)
    check(PublicHttps.validate("https://example.com/page#section").host=="example.com")
    for(bad in listOf("X\r\nInjected: 1","Bad Name"))check(runCatching { PublicHttps().get("https://example.com/",headers=mapOf(bad to "v")) }.exceptionOrNull() is IllegalArgumentException) { bad }
    check(runCatching { PublicHttps().get("https://example.com/",headers=mapOf("X-Key" to "a\r\nb")) }.exceptionOrNull() is IllegalArgumentException)
    fun read(value: String,cancelled: ()->Boolean={false})=PublicHttps.read(ByteArrayInputStream(value.toByteArray()),"https://example.com",cancelled)
    check(read("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello").body.toString(Charsets.UTF_8)=="hello")
    check(read("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nhe\r\n3\r\nllo\r\n0\r\n\r\n").body.toString(Charsets.UTF_8)=="hello")
    for(raw in listOf("HTTP/1.1 200 OK\r\nContent-Length: 9999999\r\n\r\n", "HTTP/1.1 200 OK\r\nContent-Length: 3\r\nContent-Length: 5\r\n\r\n", "HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhi","HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\n\r\n"))check(runCatching { read(raw) }.isFailure)
    check(runCatching { read("HTTP/1.1 200 OK\r\n\r\n") { true } }.isFailure)
    check(WebText.text("<p>Hello &amp; world</p><script>steal()</script>")=="Hello & world")
    check(WebText.text("<nav>noise</nav><main><h1>Title</h1><p>Actual contents</p></main><footer>noise</footer>")=="Title\nActual contents")
    val html="""<a href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2F&amp;rut=abc" class='result-link'>Example &amp; source</a><td class='result-snippet'>Real <b>snippet</b></td>"""
    val search=WebText.search(html);check(search.sources.single()["url"]=="https://example.com/" && "Real snippet" in search.output)
    val titleBoundary=WebText.search("<a class='result-link' href='https://example.com'>${"界".repeat(199)}🚀tail</a>")
    check(titleBoundary.sources.single()["title"]=="界".repeat(199)+"🚀")
    check(runCatching { WebText.search("<form id='challenge-form'>Captcha</form>") }.isFailure)
    check(runCatching { WebText.search("unexpected provider markup") }.isFailure)
    val longSearch=(1..5).joinToString { "<a class='result-link' href='https://example.com/${"x".repeat(1900)}'>${"界".repeat(300)}</a><td class='result-snippet'>${"界".repeat(1500)}</td>" }
    check(WebText.search(longSearch).output.toByteArray().size<=32768)
    val unicode=WebText.page(PublicHttps.Response("https://example.com",200,mapOf("content-type" to "text/plain"),"界😀".repeat(10000).toByteArray()))
    check(unicode.output.toByteArray().size<=32768 && unicode.metadata["paged"]==true && unicode.output.length<=4096)
    check(!unicode.output.last().isHighSurrogate())
    println("Web tools passed: public-address guard, HTTPS-only URLs, bounded HTTP framing/cancellation, inert text and keyless search parsing")
}
