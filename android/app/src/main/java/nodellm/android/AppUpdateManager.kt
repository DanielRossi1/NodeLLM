package nodellm.android

import android.content.Intent
import android.net.Uri
import com.google.gson.JsonParser
import nodellm.gateway.AppUpdatePolicy
import nodellm.gateway.JsonDepth
import nodellm.gateway.PublicHttps
import java.io.File
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * App self-update from GitHub Releases: automatic check/download/verify after the master's one consent tap.
 * Android still shows its system installer confirmation; a regular app cannot install silently.
 */
class AppUpdateManager(private val node: NodeRuntime) {
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "nodellm-update").apply { isDaemon = true } }
    private val prefs get() = node.preferences
    fun currentVersion(): String = runCatching { node.context.packageManager.getPackageInfo(node.context.packageName, 0).versionName }.getOrNull() ?: "0.0.0"
    fun availableVersion(): String? = prefs.getString(KEY_VERSION, null)
    fun state(): String = prefs.getString(KEY_STATE, "idle") ?: "idle"
    fun progress(): Int = prefs.getInt(KEY_PROGRESS, 0)
    fun error(): String? = prefs.getString(KEY_ERROR, null)
    private fun put(state: String, version: String? = availableVersion(), progress: Int = progress(), error: String? = null) {
        prefs.edit().putString(KEY_STATE, state).putString(KEY_VERSION, version).putInt(KEY_PROGRESS, progress).putString(KEY_ERROR, error).commit()
    }
    fun maybeCheckAtStartup() {
        // A process death can strand a transient state in prefs; settle it from what is actually on disk and installed.
        val settled = AppUpdatePolicy.settledState(currentVersion(), availableVersion(), downloadedFile() != null, state())
        if (settled != (state() to availableVersion())) put(settled.first, version = settled.second, progress = if (settled.first == "idle") 0 else progress())
        if (System.currentTimeMillis() - prefs.getLong(KEY_CHECKED, 0L) > DAY_MILLIS) checkAsync()
    }
    fun checkAsync() { put("checking"); worker.execute { runCatching { checkNow() }.onFailure { put("failed", error = it.message?.take(200)) } } }
    /** The master's consent action: check if needed, download and verify, then open the system installer. */
    fun startAsync() {
        if (state() in setOf("checking", "downloading", "installing")) return
        put("checking")
        worker.execute {
            runCatching {
                if (state() == "downloaded" && downloadedFile()?.exists() == true) { launchInstall(); return@runCatching }
                val release = availableVersion()?.let { cachedRelease() } ?: checkNow() ?: run { put("idle", version = null); return@runCatching }
                download(release); launchInstall()
            }.onFailure { put("failed", error = it.message?.take(200)) }
        }
    }
    private fun cachedRelease(): AppUpdatePolicy.Release? {
        val version = availableVersion() ?: return null
        val apkUrl = prefs.getString(KEY_APK_URL, null) ?: return null
        return AppUpdatePolicy.Release(version, "", prefs.getString(KEY_APK_NAME, "") ?: "", apkUrl, prefs.getString(KEY_SHA_URL, null))
    }
    private fun checkNow(): AppUpdatePolicy.Release? {
        put("checking")
        val response = PublicHttps().get(LATEST_URL, { false }, headers = mapOf("Accept" to "application/vnd.github+json"))
        check(response.status == 200) { "GitHub unavailable (HTTP ${response.status})" }
        JsonDepth.enforce(response.body)
        val release = AppUpdatePolicy.parseLatest(JsonParser.parseString(response.body.decodeToString()).asJsonObject, currentVersion())
        prefs.edit().putLong(KEY_CHECKED, System.currentTimeMillis()).commit()
        if (release == null) { put("idle", version = null); return null }
        prefs.edit().putString(KEY_APK_URL, release.apkUrl).putString(KEY_APK_NAME, release.apkName).putString(KEY_SHA_URL, release.sha256Url).commit()
        put("available", version = release.version, progress = 0)
        return release
    }
    private fun downloadedFile(): File? = availableVersion()?.let { File(updateDir(), "nodellm-$it.apk").takeIf { file -> file.isFile && file.length() > 0 } }
    private fun updateDir(): File = File(node.context.cacheDir, "updates").apply { mkdirs() }
    private fun download(release: AppUpdatePolicy.Release) {
        put("downloading", version = release.version, progress = 0)
        val expected = release.sha256Url?.let { hashToken(readHttpsText(it)) ?: error("Checksum asset is unreadable") }
        val target = File(updateDir(), release.apkName.ifBlank { "nodellm-${release.version}.apk" })
        val temp = File(updateDir(), target.name + ".part")
        streamHttps(release.apkUrl, temp, onProgress = { percent -> if (percent % 5 == 0) put("downloading", version = release.version, progress = percent) })
        if (expected != null) {
            val actual = sha256(temp); check(actual == expected) { "Downloaded APK checksum mismatch" }
        }
        check(temp.renameTo(target) || target.exists()) { "Could not save the downloaded update" }
        prefs.edit().putString(KEY_APK_URL, release.apkUrl).putString(KEY_APK_NAME, release.apkName).putString(KEY_SHA_URL, release.sha256Url).commit()
        put("downloaded", version = release.version, progress = 100)
    }
    private fun launchInstall() {
        val file = downloadedFile() ?: error("No downloaded update to install")
        val manager = node.context.packageManager
        if (!manager.canRequestPackageInstalls()) {
            put("downloaded", error = "Allow installing apps from NodeLLM, then tap Update again")
            node.context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + node.context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val root = File(node.context.cacheDir, SharedFileProvider.FOLDER); val id = java.util.UUID.randomUUID().toString()
        val folder = File(root, id).apply { check(mkdirs()) }; val copy = File(folder, file.name); file.copyTo(copy, overwrite = true); folder.setLastModified(System.currentTimeMillis())
        val uri = Uri.Builder().scheme("content").authority(SharedFileProvider.AUTHORITY).appendPath(id).appendPath(copy.name).build()
        node.context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        put("installing")
    }
    private fun readHttpsText(url: String): String {
        val temp = File(updateDir(), "checksum.txt"); streamHttps(url, temp, null, 65_536); return temp.readText()
    }
    private fun hashToken(text: String): String? = Regex("[0-9a-fA-F]{64}").find(text)?.value?.lowercase()
    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256"); file.inputStream().use { input -> val buffer = ByteArray(8192); while (true) { val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) } }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    /** Streaming HTTPS download with a fixed host allowlist and manual redirect validation. */
    private fun streamHttps(url: String, target: File, onProgress: ((Int) -> Unit)?, maxBytes: Long = MAX_APK_BYTES) {
        var current = url; var downloaded = 0L
        for (hop in 0..4) {
            val uri = java.net.URI(current); require(uri.scheme == "https" && uri.host?.lowercase() in HOSTS) { "Update URL is not an HTTPS GitHub URL" }
            val connection = (uri.toURL().openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false; connectTimeout = 10_000; readTimeout = 30_000
                setRequestProperty("Accept", "application/octet-stream"); setRequestProperty("User-Agent", "NodeLLM")
            }
            try {
                val status = connection.responseCode
                if (status in setOf(301, 302, 303, 307, 308)) { current = uri.resolve(connection.getHeaderField("Location") ?: error("Redirect without destination")).toString(); continue }
                check(status == 200) { "Update download unavailable (HTTP $status)" }
                val total = connection.contentLengthLong.coerceAtLeast(0); var lastPercent = -1
                connection.inputStream.use { input -> target.outputStream().use { output ->
                    val buffer = ByteArray(8192); while (true) { val read = input.read(buffer); if (read < 0) break; downloaded += read; check(downloaded <= maxBytes) { "Update download is too large" }; output.write(buffer, 0, read)
                        if (onProgress != null && total > 0) { val percent = (downloaded * 100 / total).toInt(); if (percent != lastPercent) { lastPercent = percent; onProgress(percent) } } }
                } }
                return
            } finally { connection.disconnect() }
        }
        error("Too many update redirects")
    }
    companion object {
        private const val DAY_MILLIS = 86_400_000L; private const val MAX_APK_BYTES = 200L * 1024 * 1024
        private const val LATEST_URL = "https://api.github.com/repos/DanielRossi1/NodeLLM/releases/latest"
        private val HOSTS = setOf("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com", "api.github.com")
        private const val KEY_CHECKED = "update-last-check"; private const val KEY_STATE = "update-state"; private const val KEY_VERSION = "update-version"
        private const val KEY_PROGRESS = "update-progress"; private const val KEY_ERROR = "update-error"; private const val KEY_APK_URL = "update-apk-url"
        private const val KEY_APK_NAME = "update-apk-name"; private const val KEY_SHA_URL = "update-sha-url"
    }
}
