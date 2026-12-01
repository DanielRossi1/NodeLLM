package nodellm.gateway

import kotlin.random.Random

/** Regression (S2 F4 follow-up): WebText.search uses the linear element scan. The legacy regex is kept here only as the oracle. */
private val legacyAnchor = Regex("(?is)<a\\b([^>]*class=['\"][^'\"]*result-link[^'\"]*['\"][^>]*)>(.*?)</a>")
private val legacySnippet = Regex("(?is)<td\\b[^>]*class=['\"]result-snippet['\"][^>]*>(.*?)</td>")
private val legacyHref = Regex("href=['\"]([^'\"]+)['\"]")

/** Legacy extraction, line for line the old search(); fails in the same cases as the regex-based version did. */
private fun legacySearch(html: String): List<Map<String, String>> {
    check("anomaly.js" !in html && "challenge-form" !in html) { "verification" }
    val matches = legacyAnchor.findAll(html).toList()
    val sources = matches.take(5).mapNotNull { match ->
        val href = legacyHref.find(match.groupValues[1])?.groupValues?.get(1)?.let(WebText::entities) ?: return@mapNotNull null
        val url = if ("uddg=" in href) java.net.URLDecoder.decode(href.substringAfter("uddg=").substringBefore('&'), "UTF-8") else href
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return@mapNotNull null
        if (uri.scheme !in setOf("https", "http") || uri.host == null || uri.userInfo != null || url.length > 2048) return@mapNotNull null
        val canonical = uri.toASCIIString(); if (canonical.length > 2048) return@mapNotNull null
        val following = html.substring(match.range.last + 1).substringBefore("result-link").take(12000)
        val snippet = legacySnippet.find(following)?.groupValues?.get(1)?.let(WebText::text).orEmpty()
        mapOf("title" to WebText.text(match.groupValues[2]).takeCodePoints(200), "url" to canonical, "snippet" to snippet.take(600))
    }
    check(sources.isNotEmpty() || "No results" in html || "No more results" in html) { "unrecognized" }
    return sources
}

private val fragments = listOf(
    "<a class='result-link' href='https://example.com/a'>", "<a href=\"//duckduckgo.com/l/?uddg=https%3A%2F%2Fb.example%2F&amp;rut=1\" class=\"result-link\">",
    "<A CLASS=\"RESULT-LINK\" HREF='https://c.example/'>", "<a class='other' href='https://d.example/'>", "<a>", "<a-x class='result-link'>",
    "<abbr class='result-link' href='https://e.example/'>", "<a class='result-link' href='ftp://f.example/'>", "<a class='result-link'>",
    "</a>", "</a >", "</A>", "<td class='result-snippet'>", "<TD CLASS='RESULT-SNIPPET'>", "</td>", "<td class=\"plain\">", "<b>", "</b>",
    " text &amp; more ", "界", "\n", "result-link", "<script>x()</script>", "<", ">", "&#x41;", "</td >")

/** Random documents built from the fragments above (quotes always paired, no '>' inside a quoted value); each is compared with the oracle, failures included. */
private fun equivalence(seed: Int, documents: Int): Int {
    val random = Random(seed)
    var compared = 0
    repeat(documents) {
        val html = (1..random.nextInt(1, 40)).joinToString("") { fragments[random.nextInt(fragments.size)] }
        val expected = runCatching { legacySearch(html) }
        val actual = runCatching { WebText.search(html).sources }
        check(expected.isSuccess == actual.isSuccess) { "failure differs for ${html.take(120)}" }
        if (expected.isSuccess) check(expected.getOrThrow() == actual.getOrThrow()) { "sources differ for ${html.take(120)}" }
        compared++
    }
    return compared
}

private fun millisOf(block: () -> Unit): Long { val start = System.nanoTime(); block(); return (System.nanoTime() - start) / 1_000_000 }

fun main() {
    val examples = listOf(
        "<a href=\"//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2F&amp;rut=abc\" class='result-link'>Example &amp; source</a><td class='result-snippet'>Real <b>snippet</b></td>",
        "<a class='result-link' href='https://example.com/'>Unclosed",
        "<A CLASS='Result-Link' href='https://example.com/x'>Upper</A><TD CLASS='result-snippet'>S</TD>",
        "<a class='result-link' href='https://one.example/'>One</a><a class='result-link' href='https://two.example/'>Two</a>" +
            "<td class='result-snippet'>Snip two</td>")
    examples.forEach { html ->
        check(runCatching { legacySearch(html) }.getOrNull() == runCatching { WebText.search(html).sources }.getOrNull()) { "fixture differs: ${html.take(60)}" }
    }
    check(WebText.search(examples[0]).sources.single()["url"] == "https://example.com/")
    check(WebText.search(examples[2]).sources.single()["snippet"] == "S" && WebText.search(examples[2]).sources.single()["title"] == "Upper")
    check(WebText.search(examples[3]).sources.map { it["snippet"] } == listOf("", "Snip two")) { "a snippet belongs to the link before it" }
    val compared = equivalence(seed = 7, documents = 3000)
    // Documented difference: the legacy regex let a quoted class value contain '>' and end the tag at a later one. The scanner
    // ends the tag at the first '>', so this markup is refused as a result link.
    val quotedGreater = "<a class=\"result-link</A></td ><abbr class='result-link' href='https://e.example/'>x</a>"
    check(runCatching { legacySearch(quotedGreater) }.isSuccess && runCatching { WebText.search(quotedGreater) }.isFailure) { "documented difference" }

    // Adversarial inputs of about 4 MiB: unclosed anchors, attribute runs without '>', and nested openers under one tag.
    val size = 4 * 1024 * 1024
    val adversarial = listOf(
        "<a class='result-link' " .repeat(size / 24),
        "<a ".repeat(size / 3) + "class='result-link'>x",
        "<a class='result-link' href='https://example.com/'>".repeat(size / 52),
        "<a class='x'>".repeat(size / 13),
        "<a class='result-link' href='https://example.com/'><td class='result-snippet'>" + "<td ".repeat(size / 4),
        "<a class='result-link' href='https://example.com/'>x</a>".repeat(size / 52) + "<a ".repeat(size / 12),
    )
    val worst = adversarial.maxOf { html ->
        millisOf { runCatching { WebText.search(html) } }
    }
    check(worst < 2_000) { "adversarial search took $worst ms" }
    val legacyMillis = millisOf { runCatching { legacySearch("<a class='result-link' href='https://example.com/'>".repeat(1_000)) } }
    println("Web search scan checks passed: $compared random documents equal the legacy results, 4 MiB adversarial inputs worst ${worst} ms; legacy oracle on 1000 unclosed anchors ${legacyMillis} ms")
}
