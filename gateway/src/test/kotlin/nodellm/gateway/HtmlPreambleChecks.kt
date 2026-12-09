package nodellm.gateway

private fun run(html: String) = String(HtmlPreamble.inject(html.toByteArray(), "X()"))

fun main() {
    check(run("<!doctype html><html><head><title>t</title></head><script>a</script>") == "<!doctype html><html><head><script>X()</script><title>t</title></head><script>a</script>")
    check(run("<HTML lang=en><body>x") == "<HTML lang=en><script>X()</script><body>x")
    check(run("<!DOCTYPE html><p>x") == "<!DOCTYPE html><script>X()</script><p>x")
    check(run("<p>x<script>w()</script>") == "<script>X()</script><p>x<script>w()</script>")
    check(run("") == "<script>X()</script>")
    check(run("<header>no head tag</header>").startsWith("<script>X()</script>")) { "<header> is not <head>" }
    println("HtmlPreambleChecks OK")
}
