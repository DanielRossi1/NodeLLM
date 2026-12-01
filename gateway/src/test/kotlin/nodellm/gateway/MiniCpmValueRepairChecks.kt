package nodellm.gateway

/** Realistic MiniCPM outputs: code with quotes, newlines, '<', '&' and docstrings; truncated or malformed calls stay refused. */
fun main() {
    val fib = "def fib(n):\n    \"\"\"Return the first n Fibonacci numbers.\"\"\"\n    a, b = 0, 1\n    for _ in range(n):\n        print(a)\n        a, b = b, a + b\n\nfib(10)\n"
    fun write(content: String, path: String = "fib.py") = MiniCpmToolParser.parse(
        "<function name=\"project.write_file\"><param name=\"path\">$path</param><param name=\"content\">$content</param></function>").calls.single().arguments
    check(write(fib) == mapOf("path" to "fib.py", "content" to fib)) { "quotes and newlines must be kept byte for byte" }
    check(write("if a < b and c && d:\n    print(a)")["content"] == "if a < b and c && d:\n    print(a)") { "raw '<' and '&&'" }
    check(write("x = a<b; y = 1 & 2")["content"] == "x = a<b; y = 1 & 2") { "raw '<' without spaces and a bare '&'" }
    check(write("if a &lt; b &amp;&amp; c:\n    pass")["content"] == "if a < b && c:\n    pass") { "references already written are decoded once" }
    check(write("a &amp b &#x1f680; &#65;")["content"] == "a &amp b 🚀 A") { "a bare '&amp' without ';' is text" }
    check(write("<![CDATA[def f(x):\n    return x < 3]]> and a<b")["content"] == "def f(x):\n    return x < 3 and a<b") { "CDATA plus raw text in one value" }
    val html = "<html>\n" + "<p>row</p>\n".repeat(30) + "</html>"
    check(write(html, "index.html")["content"] == html) { "markup content with more than 16 tags is data" }
    val two = MiniCpmToolParser.parse("<function name='code.run'><param name='path'>fib.py</param></function>\n" +
        "<function name='code.run'><param name='code'>print(1 < 2)</param><param name='language'>python</param></function>")
    check(two.calls.map { it.arguments } == listOf(mapOf("path" to "fib.py"), mapOf("code" to "print(1 < 2)", "language" to "python")))
    // Languages in one call: each raw '<', '&', '>' or markup in the value is kept exactly; real tags still parse.
    fun run(language: String, code: String, prefix: String = "", suffix: String = "") = MiniCpmToolParser.parse(prefix +
        "<function name=\"code.run\"><param name=\"language\">$language</param><param name=\"code\">$code</param></function>" + suffix).calls.single().arguments
    val samples = listOf(
        "python" to "return (a < b) and (b > 0)",
        "python" to "if x < 0 and y > 1:\n    print(a[b[0]]>1)",
        "python" to "x: List<String> = []\nprint(1 << 3, 2 <= 3)",
        "sql" to "SELECT * FROM t WHERE a < 5 AND b <> 3",
        "lua" to "if a ~= b and c < d then print(\"<div>\") end",
        "javascript" to "console.log(a<b&&c>d); let s = \"<div>\";",
        "javascript" to "const xs: Array<string> = [];",
        "html" to "<div class=\"x\">a < b</div>")
    for ((language, code) in samples) check(run(language, code)["code"] == code) { "$language: $code" }
    // A run of '<' before a protocol tag between tags is one tag (the phone's `<<param`); inside values it is code.
    val phone = "<function name=\"code.run\"><<param name=\"path\">check.py</param></function>"
    check(MiniCpmToolParser.parse(phone).calls.single().arguments == mapOf("path" to "check.py")) { "phone string: doubled < before param" }
    check(MiniCpmToolParser.parse("<<function name=\"code.run\"><param name=\"path\">check.py</param></function>").calls.single().name == "code.run") { "<<function" }
    check(MiniCpmToolParser.parse("<function name=\"code.run\"><param name=\"path\">check.py<</param></function>").calls.single().arguments == mapOf("path" to "check.py")) { "<</param>" }
    check(MiniCpmToolParser.parse("<function name=\"code.run\">< <param name=\"path\">check.py</param></function>").calls.single().arguments == mapOf("path" to "check.py")) { "< <param" }
    val inValues = MiniCpmToolParser.parse("<function name=\"code.run\"><param name=\"language\">python</param><param name=\"code\">x <<= 1; y = a << 2; s = \"<<param name='a'>\"</param></function>").calls.single().arguments
    check(inValues["code"] == "x <<= 1; y = a << 2; s = \"<<param name='a'>\"") { "code inside a value keeps '<<' and tag-like text: ${inValues["code"]}" }
    check(run("python", "print(a < b)", prefix = "Ecco: ")["code"] == "print(a < b)") { "prose before the call" }
    check(run("python", "print(a < b)", prefix = "```xml\n", suffix = "\n```")["code"] == "print(a < b)") { "fenced call" }
    check(run("python", "print(a < b)", suffix = "\n")["language"] == "python") { "trailing whitespace" }
    // The normalizer alone: Qwen tag names too; values untouched; '<' runs before non-protocol text kept.
    check(XmlTagSpacing.normalize("<<function=code.run><< parameter=code>a << 2</parameter></function>") == "<function=code.run><parameter=code>a << 2</parameter></function>") { "Qwen names" }
    check(XmlTagSpacing.normalize("<param name=\"c\">x <<param name=\"y\"></param>") == "<param name=\"c\">x <<param name=\"y\"></param>") { "tag-like text in a value" }
    check(XmlTagSpacing.normalize("<<calls><<3</calls>") == "<calls><<3</calls>") { "non-protocol '<' kept" }
    for (bad in listOf(
        "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(a)</param><3</function>",
        "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(a)</param><<3</function>",
        "<function name=\"code.run\"><<3 param name=\"code\">print(a)</param></function>",
        "<function name=\"project.write_file\"><param name=\"path\">fib.py</param><param name=\"content\">def f(x):\n    print(x < 3)",
        "<function name=\"project.write_file\"><param name=\"path\">fib.py</param><param name=\"content\">print(1)</function>",
        "<function name=\"project.write_file\"><param name=\"path\">fib.py</param><param name=\"content\"><![CDATA[print(1 < 2)",
        "<function name=\"code.run\"><!DOCTYPE a [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><param name=\"code\">&x; < 1</param></function>",
        "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(1 < 2)</param></function> and then more text",
        "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(1 < 2)</param></function><?xml version='1.0'?>")) {
        check(runCatching { MiniCpmToolParser.parse(bad) }.exceptionOrNull() is ToolProtocolError) { bad }
    }
    println("MiniCPM value repair checks passed: raw code and markup in values, references and CDATA kept, truncated or malformed calls refused")
}
