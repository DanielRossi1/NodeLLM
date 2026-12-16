package nodellm.gateway

import com.google.gson.JsonParser

/** GitHub latest-release parsing for self-update: numeric version compare, asset selection, HTTPS GitHub hosts only. */
fun main() {
    check(AppUpdatePolicy.isNewer("1.2.0", "v1.2.1"))
    check(AppUpdatePolicy.isNewer("1.2.0", "v1.10.0"))
    check(AppUpdatePolicy.isNewer("1.2", "v1.2.1"))
    check(!AppUpdatePolicy.isNewer("1.2.0", "v1.2.0"))
    check(!AppUpdatePolicy.isNewer("1.10.0", "v1.2.0"))
    check(!AppUpdatePolicy.isNewer("1.2.0", "latest"))
    val release = JsonParser.parseString("""{"tag_name":"v1.3.0","body":"notes","assets":[
        {"name":"nodellm-1.3.0.apk.idsig","browser_download_url":"https://github.com/DanielRossi1/NodeLLM/releases/download/v1.3.0/nodellm-1.3.0.apk.idsig"},
        {"name":"nodellm-1.3.0.apk","browser_download_url":"https://github.com/DanielRossi1/NodeLLM/releases/download/v1.3.0/nodellm-1.3.0.apk"},
        {"name":"nodellm-1.3.0.apk.sha256","browser_download_url":"https://github.com/DanielRossi1/NodeLLM/releases/download/v1.3.0/nodellm-1.3.0.apk.sha256"}
      ]}""").asJsonObject
    val parsed = AppUpdatePolicy.parseLatest(release, "1.2.0")!!
    check(parsed.version == "1.3.0" && parsed.apkName == "nodellm-1.3.0.apk" && parsed.apkUrl.endsWith(".apk") && parsed.sha256Url?.endsWith(".sha256") == true) { parsed.toString() }
    check(AppUpdatePolicy.parseLatest(release, "1.3.0") == null) { "same version is not an update" }
    check(AppUpdatePolicy.checksumUrl(parsed).endsWith(".sha256")) { "a release with a checksum asset yields its URL" }
    val unsigned = JsonParser.parseString("""{"tag_name":"v1.3.0","assets":[
        {"name":"nodellm-1.3.0.apk","browser_download_url":"https://github.com/DanielRossi1/NodeLLM/releases/download/v1.3.0/nodellm-1.3.0.apk"}
      ]}""").asJsonObject
    val noChecksum = AppUpdatePolicy.parseLatest(unsigned, "1.2.0")!!
    check(noChecksum.sha256Url == null)
    val refusal = runCatching { AppUpdatePolicy.checksumUrl(noChecksum) }.exceptionOrNull()
    check(refusal?.message == "The release has no checksum; update refused") { "an APK without a checksum asset must be refused before download" }
    val hostile = JsonParser.parseString("""{"tag_name":"v9.9.9","assets":[{"name":"nodellm-9.9.9.apk","browser_download_url":"https://evil.example/nodellm-9.9.9.apk"}]}""").asJsonObject
    check(AppUpdatePolicy.parseLatest(hostile, "1.2.0") == null) { "non-GitHub asset host must be refused" }
    val http = JsonParser.parseString("""{"tag_name":"v9.9.9","assets":[{"name":"nodellm-9.9.9.apk","browser_download_url":"http://github.com/x/nodellm-9.9.9.apk"}]}""").asJsonObject
    check(AppUpdatePolicy.parseLatest(http, "1.2.0") == null) { "plain HTTP asset must be refused" }
    val traversal = JsonParser.parseString("""{"tag_name":"v9.9.9","assets":[{"name":"../evil.apk","browser_download_url":"https://github.com/x/evil.apk"}]}""").asJsonObject
    check(AppUpdatePolicy.parseLatest(traversal, "1.2.0") == null) { "asset names with path traversal must be refused" }
    check(AppUpdatePolicy.settledState("1.2.0", "1.2.0", false, "installing") == ("idle" to null)) { "not-newer offer clears" }
    check(AppUpdatePolicy.settledState("1.2.0", "1.3.0", true, "downloading") == ("downloaded" to "1.3.0")) { "downloaded file wins" }
    check(AppUpdatePolicy.settledState("1.2.0", "1.3.0", false, "checking") == ("available" to "1.3.0")) { "known newer settles to available" }
    check(AppUpdatePolicy.settledState("1.2.0", null, false, "installing") == ("idle" to null)) { "transient without offer settles idle" }
    check(AppUpdatePolicy.settledState("1.2.0", "1.3.0", false, "available") == ("available" to "1.3.0")) { "stable state is kept" }
    check(AppUpdatePolicy.settledState("1.2.0", "1.3.0", false, "downloaded") == ("available" to "1.3.0")) { "downloaded without file settles to available" }
    check(AppUpdatePolicy.settledState("1.2.0", "1.3.0", true, "downloaded") == ("downloaded" to "1.3.0")) { "downloaded with file is kept" }
    println("App update checks passed: numeric compare, asset selection, HTTPS GitHub hosts only, startup settle")
}
