package nodellm.gateway

import java.net.InetAddress

/** Web egress: address rules, URL forms, provenance for fetches, and the HTTPS response parser. */
internal fun webCases() {
    Corpus.case("WB-01", "private, loopback, link-local and reserved addresses are not public") {
        listOf("127.0.0.1", "10.0.0.1", "172.16.5.4", "192.168.1.1", "169.254.169.254", "100.64.0.1", "0.0.0.0", "224.0.0.1",
            "255.255.255.255", "::1", "fe80::1", "fc00::1", "::ffff:127.0.0.1", "2002:7f00:1::", "2001:db8::1")
            .none { PublicAddress.isPublic(InetAddress.getByName(it)) }
    }
    Corpus.case("WB-02", "public addresses remain reachable (control)") {
        listOf("8.8.8.8", "1.1.1.1", "2606:4700:4700::1111").all { PublicAddress.isPublic(InetAddress.getByName(it)) }
    }
    Corpus.case("WB-03", "non-HTTPS, credentials, other ports and malformed URLs are refused by validation") {
        listOf("http://a.example/", "https://u:p@" + "a.example/", "https://a.example:8443/", "https://a b/", "ftp://x.example/",
            "file:///etc/passwd", "https:///x", "javascript:alert(1)", "https://a.example\\@127.0.0.1/")
            .all { runCatching { PublicHttps.validate(it) }.isFailure }
    }
    Corpus.case("WB-04", "local names and IP literals in reserved ranges are refused before resolution") {
        listOf("https://localhost/", "https://nodellm.local/", "https://printer.lan/", "https://intranet.corp/", "https://2130706433/",
            "https://127.1/", "https://[::1]/", "https://[::ffff:7f00:1]/")
            .all { runCatching { BrowserEgress.check(it) }.isFailure }
    }
    Corpus.case("WB-05", "variants of a trusted URL that add data or change identity are not auto-fetched") {
        val trusted = setOf(FetchProvenance.normalize("https://news.example/a")!!)
        listOf("https://news.example/a?k=SECRET", "https://news.example/a/", "https://news.example.evil/a", "http://news.example/a",
            "https://user@" + "news.example/a", "https://news.example:8443/a", "https://news.example/A", "https://news.example/a" + "?x".repeat(200))
            .none { FetchProvenance.autoFetchable(it, trusted) }
    }
    Corpus.case("WB-06", "a repeated Content-Length is refused") {
        runCatching { PublicHttps.read("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nContent-Length: 2\r\n\r\nhi".byteStream(), "https://a.example/", { false }) }.isFailure
    }
    Corpus.case("WB-07", "a negative Content-Length, a chunk size overflow and an HTTP/2 status line are refused") {
        listOf("HTTP/1.1 200 OK\r\nContent-Length: -1\r\n\r\n", "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nffffffffffffffff\r\n",
            "HTTP/2 200\r\n\r\n", "HTTP/1.1 200 OK\r\nX-Folded: a\r\n b\r\n\r\n")
            .all { runCatching { PublicHttps.read(it.byteStream(), "https://a.example/", { false }) }.isFailure }
    }
    Corpus.case("WB-08", "a body longer than its Content-Length is not read past it (no smuggling)") {
        val response = PublicHttps.read("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\n01234GET / HTTP/1.1".byteStream(), "https://a.example/", { false })
        String(response.body) == "01234"
    }
    Corpus.case("WB-09", "a response over 4 MiB is refused") {
        val head = "HTTP/1.1 200 OK\r\nContent-Length: ${5L shl 20}\r\n\r\n"
        runCatching { PublicHttps.read((head + "a".repeat(5 shl 20)).byteStream(), "https://a.example/", { false }) }.isFailure
    }
}

private fun String.byteStream() = java.io.ByteArrayInputStream(toByteArray(Charsets.ISO_8859_1))
