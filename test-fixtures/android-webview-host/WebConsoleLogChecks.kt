package nodellm.android

/** WebView diagnostics: only warnings and errors are logged, with redacted, capped text and no query strings. */
fun main() {
    check(WebConsoleLog.consoleLine("LOG", "https://nodellm.local/app.js", 3, "user chat text") == null) { "LOG is dropped" }
    check(WebConsoleLog.consoleLine("DEBUG", "https://nodellm.local/app.js", 3, "x") == null) { "DEBUG is dropped" }
    check(WebConsoleLog.consoleLine("TIP", "https://nodellm.local/app.js", 3, "x") == null) { "TIP is dropped" }
    val warning = WebConsoleLog.consoleLine("WARNING", "https://nodellm.local/static/image-params.js?v=3", 12, "slow")
    check(warning == "WARNING image-params.js:12 slow") { "warning keeps level, basename and line only: $warning" }
    check(WebConsoleLog.consoleLine("ERROR", "https://nodellm.local/app.js", 7, "boom")
        == "ERROR app.js:7 boom") { "uncaught errors are reported as ERROR" }

    check(WebConsoleLog.assetPath("https://nodellm.local/index.html?key=abc#frag") == "https://nodellm.local/index.html") {
        "query and fragment are removed from asset paths"
    }
    check(WebConsoleLog.httpErrorLine("/js/missing.js?token=secret", 404) == "HTTP 404 for /js/missing.js") {
        "HTTP error lines carry the path only"
    }
    check(WebConsoleLog.missingAssetLine("/js/image-params.js") == "Asset not served: /js/image-params.js") {
        "missing asset lines carry the path"
    }

    val bearerLine = WebConsoleLog.text("auth Bearer abc.def-123_XYZ failed")
    check(!bearerLine.contains("abc.def-123_XYZ") && bearerLine.contains("Bearer [redacted]")) { "bearer tokens are removed: $bearerLine" }
    val keyLine = WebConsoleLog.text("call key=sk-live-secret-987&x=1 done")
    check(!keyLine.contains("sk-live-secret") && keyLine.contains("key=[redacted]")) { "key= values are removed: $keyLine" }
    val prefixed = WebConsoleLog.text("token sk-abcdefghijk1234 here")
    check(!prefixed.contains("sk-abcdefghijk1234")) { "prefixed API keys are removed: $prefixed" }
    val urlLine = WebConsoleLog.text("GET https://example.org/a?session=zzz now")
    check(urlLine == "GET https://example.org/a now") { "URL query strings are removed: $urlLine" }

    val long = WebConsoleLog.text("a".repeat(1000))
    check(long.length == WebConsoleLog.MAX_MESSAGE_LENGTH && long.endsWith("...")) { "messages are capped at 300 characters" }
    check(WebConsoleLog.text("line one\nline two\r\nthree") == "line one line two three") { "line breaks are collapsed" }
    check(WebConsoleLog.text("short") == "short") { "short messages are unchanged" }
    checkSecretPatterns()
    checkAdversarialInputsAreBounded()
    println("Web console log checks passed: levels filtered, query strings and secrets redacted, messages capped at 300 characters.")
}

/** One sample per redaction pattern: the secret value must not survive in the logged text. */
private fun checkSecretPatterns() {
    val samples = listOf(
        "hf token" to ("token " + "hf_" + "AbCdEfGhIjKlMnOpQrStUvWxYz0123" to "AbCdEfGhIjKlMnOpQrStUvWxYz0123"),
        "github fine-grained pat" to ("pat " + "github" + "_pat_" + "11ABCDEFG0123456789_abcdefghijklmnop" to "11ABCDEFG0123456789_abcdefghijklmnop"),
        "JSON api_key" to ("""body {"api_key": "zq9Lm3Xv7Rt2Yk8P"}""" to "zq9Lm3Xv7Rt2Yk8P"),
        "X-Api-Key header" to ("X-Api-Key: " + "vN4kR8pQ2sT6wY1z" to "vN4kR8pQ2sT6wY1z"),
        "Authorization Basic header" to ("Authorization: Basic dXNlcjpzZWNyZXQxMjM=" to "dXNlcjpzZWNyZXQxMjM="),
        "bare Basic credentials" to ("sent Basic dXNlcjpzZWNyZXQ= ok" to "dXNlcjpzZWNyZXQ="),
        "Google AIza key" to ("key " + "AIza" + "SyD9x3Lq7Vb2Nm5Kp8Rt1Wy4Zc6Hj0Ue3Ia" to "AIza" + "SyD9x3Lq7Vb2Nm5Kp8Rt1Wy4Zc6Hj0Ue3Ia"),
        "Slack xoxb token" to ("slack " + "xox" + "b-1234567890-abcdefABCDEF" to "xox" + "b-1234567890-abcdefABCDEF"),
        "password value" to ("login password: hunter2plus here" to "hunter2plus"),
        "node API key" to ("key 0123abcd-0123-4567-89ab-0123456789ab.AbCdEfGhIjKlMnOpQrStUvWxYz0123456789ABCDEF_ ok" to "0123abcd-0123-4567-89ab-0123456789ab.AbCdEfGhIjKlMnOpQrStUvWxYz0123456789ABCDEF_"),
        "URL user and password" to ("open https://user:pw-secret" + "@" + "example.org/a" to "pw-secret"),
        "quoted password with spaces" to ("""login {"password": "correct horse battery staple"}""" to "correct horse battery staple"),
        "unquoted password with spaces" to ("login password: correct horse battery staple" to "correct horse battery staple"),
    )
    for ((name, sample) in samples) {
        val (input, secret) = sample
        val logged = WebConsoleLog.text(input)
        check(!logged.contains(secret)) { "$name is redacted: $logged" }
    }
    val pem = WebConsoleLog.text("key -----BEGIN " + "RSA PRIVATE KEY----- end")
    check(!pem.contains("BEGIN RSA PRIVATE KEY") && pem.contains("[redacted]")) { "PEM private key headers are redacted: $pem" }
}

/** Each adversarial 100 KB input must redact or format within the time limit, so no redaction can backtrack quadratically. */
private fun checkAdversarialInputsAreBounded() {
    val size = 100_000
    val inputs = listOf(
        "password" + " ".repeat(size) + "x",
        "authorization:" + " ".repeat(size),
        "bearer " + " ".repeat(size),
        "Basic " + "A".repeat(size),
        "\"api_key\" ".repeat(size / 11),
        "hf_" + "a".repeat(size),
        "-----BEGIN " + "A ".repeat(size / 2),
        "a".repeat(size),
        "a".repeat(size) + "://" + "b".repeat(size),
        "xoxb-" + "1".repeat(size),
        "password: \"" + "a b ".repeat(size / 4),
        "https://" + "a/@".repeat(size / 3),
        "https://" + "u".repeat(size) + " ",
    )
    for (input in inputs) {
        val started = System.nanoTime()
        val logged = WebConsoleLog.text(input)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        check(elapsedMs < 1_500) { "redaction of a ${input.length}-character input took $elapsedMs ms" }
        check(logged.length <= WebConsoleLog.MAX_MESSAGE_LENGTH) { "adversarial output stays capped" }
    }
}
