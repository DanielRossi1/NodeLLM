package nodellm.gateway

import com.google.gson.JsonObject

/** Latest-release parsing for app self-update: pure and host-testable; Android owns network, files and the installer. */
object AppUpdatePolicy {
    data class Release(val version: String, val notes: String, val apkName: String, val apkUrl: String, val sha256Url: String?)
    private val hosts = setOf("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com", "api.github.com")

    /** Startup settle after a process death: transient states resolve from disk+installed version; stale offers clear. */
    fun settledState(currentVersion: String, knownVersion: String?, hasDownload: Boolean, state: String): Pair<String, String?> {
        if (knownVersion != null && !isNewer(currentVersion, knownVersion)) return "idle" to null
        if (state == "downloaded" && !hasDownload) return (if (knownVersion != null) "available" else "idle") to knownVersion
        if (state in setOf("checking", "downloading", "installing"))
            return (if (hasDownload) "downloaded" else if (knownVersion != null) "available" else "idle") to knownVersion
        return state to knownVersion
    }

    /** The checksum asset an update must be verified against. A release without one is refused before any APK byte is fetched. */
    fun checksumUrl(release: Release): String = release.sha256Url ?: error("The release has no checksum; update refused")

    fun isNewer(current: String, latestTag: String): Boolean {
        val a = parts(current); val b = parts(latestTag.removePrefix("v"))
        if (a == null || b == null) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (y != x) return y > x
        }
        return false
    }
    private fun parts(version: String): List<Int>? = version.trim().removePrefix("v").split('.').takeIf { it.isNotEmpty() && it.size <= 4 }
        ?.map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: return null }

    fun parseLatest(release: JsonObject, currentVersion: String): Release? {
        val tag = release.text("tag_name"); if (tag.isBlank() || !isNewer(currentVersion, tag)) return null
        val version = tag.removePrefix("v")
        val assets = release.getAsJsonArray("assets") ?: return null
        var apkName = ""; var apkUrl = ""; var shaUrl: String? = null
        for (asset in assets) {
            val entry = asset.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val name = entry.text("name"); val url = entry.text("browser_download_url")
            if (!validUrl(url)) continue
            if (name == "nodellm-$version.apk") { apkName = name; apkUrl = url }
            else if (apkName.isEmpty() && name.endsWith(".apk") && !name.contains("unsigned") && name.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*")) && !name.contains("..")) { apkName = name; apkUrl = url }
            if (name.endsWith(".sha256")) shaUrl = url
        }
        if (apkUrl.isBlank()) return null
        return Release(version, release.text("body").take(4000), apkName, apkUrl, shaUrl)
    }
    private fun validUrl(url: String): Boolean = runCatching {
        val uri = java.net.URI(url); uri.scheme == "https" && uri.host?.lowercase() in hosts && uri.userInfo == null
    }.getOrDefault(false)
    private fun JsonObject.text(key: String): String = get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: ""
}
