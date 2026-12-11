package nodellm.android

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Loopback HTTP server for the browser smoke: fixture pages, a slow page, and a log of what actually reached it. */
class BrowserFixture : AutoCloseable {
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val port get() = server.localPort
    /** "METHOD path" of every request that reached the server, and whether any asked for a WebSocket upgrade. */
    val requests = CopyOnWriteArrayList<String>()
    @Volatile var upgrades = 0

    private fun page(body: String, title: String = "Fixture") = "<!doctype html><html><head><title>$title</title></head><body>$body</body></html>"
    private val pages = mapOf(
        "/" to page("""<h1>Hello fixture</h1><p>Caffè ☕ text <b>inline</b> run.</p><a href="/next">Next page</a><a href="/redirect">Redirecting</a>
            <form action="/search" method="get"><input name="q" placeholder="Search"><button type="submit">Go</button></form>
            <form action="/post" method="post"><button type="submit">Send post</button></form><div id="c"></div><div id="ws"></div>
            <script>var b=document.cookie;document.cookie='sess=1';document.getElementById('c').textContent='cookie-before:['+b+']';
            var w=new Worker(URL.createObjectURL(new Blob(['try{var s=new WebSocket("ws://127.0.0.1:$port/socket");s.onopen=function(){postMessage("open")};s.onerror=function(){postMessage("error")}}catch(e){postMessage("blocked")}'])));
            w.onmessage=function(m){document.getElementById('ws').textContent='ws:'+m.data};
            try{new WebSocket('ws://127.0.0.1:$port/socket')}catch(e){document.getElementById('ws').textContent+=' page-ws:blocked'}</script>"""),
        "/next" to page("""<p>Second page</p><a href="/">Back home</a>""", "Next"),
        "/sw" to page("""<div id="sw">sw:pending</div><script>try{navigator.serviceWorker.register('/sw.js').then(function(){document.getElementById('sw').textContent='sw:registered'}).catch(function(){document.getElementById('sw').textContent='sw:rejected'})}catch(e){document.getElementById('sw').textContent='sw:blocked'}</script>""", "SW"),
        "/slow" to "")

    private val acceptor = thread(isDaemon = true) {
        while (!server.isClosed) runCatching { val socket = server.accept(); thread(isDaemon = true) { serve(socket) } }
    }

    private fun serve(socket: java.net.Socket) { socket.use {
        val reader = it.getInputStream().bufferedReader(); val first = reader.readLine() ?: return@use
        val headers = generateSequence { reader.readLine()?.takeIf { line -> line.isNotEmpty() } }.toList()
        if (headers.any { h -> h.startsWith("Upgrade:", true) }) upgrades++
        val (method, target) = first.split(' ').let { p -> p[0] to p[1] }; val path = target.substringBefore('?')
        requests += "$method $target"
        if (path == "/slow") Thread.sleep(20_000)
        val (status, location, body) = when {
            path == "/redirect" -> Triple("302 Found", "/next", "")
            path == "/search" -> Triple("200 OK", null, page("<p>Results for ${java.net.URLDecoder.decode(target.substringAfter("q=", ""), "UTF-8").substringBefore('&')}</p>", "Results"))
            path == "/sw.js" -> Triple("200 OK", null, """try{new WebSocket('ws://127.0.0.1:$port/socket')}catch(e){}""")
            path == "/xhtml" -> Triple("200 OK", null, """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>XHTML fixture</title></head><body><p>xhtml-fixture</p><script>try{new WebSocket('ws://127.0.0.1:$port/socket')}catch(e){}</script></body></html>""")
            path in pages -> Triple("200 OK", null, pages.getValue(path))
            else -> Triple("404 Not Found", null, page("<p>missing</p>"))
        }
        val type = when (path) { "/sw.js" -> "application/javascript; charset=utf-8"; "/xhtml" -> "application/xhtml+xml"; else -> "text/html; charset=utf-8" }
        val bytes = body.toByteArray()
        val head = "HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n" + (location?.let { l -> "Location: $l\r\n" } ?: "") + "\r\n"
        it.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() }
    } }

    override fun close() { server.close() }
}
