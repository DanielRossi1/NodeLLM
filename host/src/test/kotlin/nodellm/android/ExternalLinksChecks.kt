package nodellm.android

import nodellm.core.ExternalLinks


/** BUG-022: which tapped links may open in the system browser (pure policy; the gesture/main-frame gate needs the target). */
fun main() {
    check(ExternalLinks.allowed("https", "example.org", null) && ExternalLinks.allowed("HTTP", "example.org", null))
    for ((scheme, host, user) in listOf(Triple("javascript", null, null), Triple("intent", "x", null), Triple("file", "", null),
            Triple("content", "nodellm.android.files", null), Triple("https", "", null), Triple("https", null, null),
            Triple("https", "example.org", "user:pass"), Triple(null, "example.org", null)))
        check(!ExternalLinks.allowed(scheme, host, user)) { "$scheme://$host" }
    println("External link checks passed: http(s) with host and no credentials only")
}
