package nodellm.gateway

import kotlin.random.Random

/** The pre-fix regex pipeline of WebText.text, kept only as an oracle for equivalence on small inputs. */
private fun legacyText(html: String): String {
    val main = Regex("(?is)<main\\b[^>]*>(.*?)</main\\s*>").find(html)?.groupValues?.get(1) ?: html
    return WebText.entities(main.replace(Regex("(?is)<(script|style|noscript|svg|form|head|nav|footer|header)\\b[^>]*>.*?</\\1\\s*>")," ")
        .replace(Regex("(?i)</(?:p|div|h[1-6]|li|tr|section|article|br)\\s*>|<br\\s*/?>"),"\n")
        .replace(Regex("<[^>]{0,8192}>")," ")).replace(Regex("[\\t \\r]+")," ").replace(Regex(" *\n *"),"\n").replace(Regex("\n{3,}"),"\n\n").trim()
}

private val fragments = listOf("<script>", "</script>", "<SCRIPT type='x'>", "</Script >", "<style>", "</style>", "<main>", "</main >",
    "<main class=\"m\">", "<p>", "</p>", "<br/>", "<br>", "<head>", "<header>", "</header>", "<nav", "</nav>", "<form x=1>", "</form>",
    "<svg>", "</svg>", "<noscript>", "</noscript>", "<footer>", "</footer>", "<b>", "</b>", ">", "<", "</", "<scripts>", "<mainly>",
    "text", " ", "  ", "\n", "\n\n\n", "\t", "&amp;", "&#x41;", "&unknown;", "é", "<a href='u'>link</a>")

private fun linearAndEquivalent() {
    val random = Random(20261122)
    repeat(3_000) { round ->
        val input = buildString { repeat(random.nextInt(1, 40)) { append(fragments[random.nextInt(fragments.size)]) } }
        val expected = legacyText(input)
        val actual = WebText.text(input)
        check(actual == expected) { "Round $round diverged for ${input.take(200)}: expected [$expected] actual [$actual]" }
    }
    val longTag = "x<" + "a".repeat(9_000) + ">y"
    check(WebText.text(longTag) == legacyText(longTag)) { "Tags over 8192 characters changed meaning" }
    println("WebText scanner matches the legacy regex pipeline on 3000 seeded fragments and the 8192-character tag limit")
}

private fun timed(name: String, input: String, budgetMillis: Long = 2_000) {
    val start = System.nanoTime()
    WebText.text(input)
    val millis = (System.nanoTime() - start) / 1_000_000
    println("$name: ${input.length} characters in $millis ms")
    check(millis < budgetMillis) { "$name took $millis ms" }
}

private fun adversarialPagesFinishQuickly() {
    val size = 4 * 1024 * 1024
    timed("unclosed script", "<script>".repeat(size / 8))
    timed("unclosed script without greater-than", "<script".repeat(size / 7))
    timed("unclosed main", "<main>".repeat(size / 6))
    timed("unclosed style and header", "<style>x<header>".repeat(size / 15))
    timed("only less-than signs", "<".repeat(size))
    timed("closers without openers", "</script>".repeat(size / 9))
    timed("long unclosed tag", "<" + "a ".repeat(size / 2))
    timed("many closers after openers", "<script>".repeat(size / 16) + "</SCRIPT >".repeat(size / 20))
}

fun main() {
    linearAndEquivalent()
    adversarialPagesFinishQuickly()
    println("Markup linear checks passed: equivalence with the legacy pipeline and 4 MiB adversarial pages under 2 s")
}
