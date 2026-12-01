package nodellm.android

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import nodellm.gateway.ExportFiles
import nodellm.gateway.Reply
import java.io.File
import java.util.concurrent.Executors

/** Saves a page-made file with the system document picker, or offers it to other apps with the share sheet. No storage permissions. */
internal class FileExporter(private val activity: Activity) {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "nodellm-file-export").apply { isDaemon = true } }
    private var pending: ExportFiles.Export? = null
    private var complete: ((Reply) -> Unit)? = null
    private var closed = false
    val requestCode = 15

    fun export(file: ExportFiles.Export, done: (Reply) -> Unit) {
        if (closed || complete != null) { done(Reply.error(409, "EXPORT_BUSY", "Finish the current save or share first.")); return }
        complete = done
        // Share: one private copy, then the chooser; the reply says whether the sheet opened (Android does not report the send).
        if (file.share) { worker.execute { val intent = runCatching { share(file) }.getOrNull()
            activity.runOnUiThread { if (complete !== done) return@runOnUiThread
                finish(if (intent != null && runCatching { activity.startActivity(intent) }.isSuccess) Reply.json(200, mapOf("shared" to true))
                    else Reply.error(503, "SHARE_UNAVAILABLE", "Could not open the share sheet.")) } }; return }
        pending = file
        runCatching { activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType(file.mime)
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, file.name), requestCode) }
            .onFailure { finish(Reply.error(503, "SAVE_UNAVAILABLE", "Could not open the document picker.")) }
    }
    fun result(result: Int, data: Intent?) {
        val file = pending ?: return CreatedDocuments.discard(activity, worker, result, data); val uri = data?.data; pending = null
        if (result != Activity.RESULT_OK || uri == null) { finish(Reply.json(200, mapOf("saved" to false))); return }
        worker.execute {
            val reply = try {
                (activity.contentResolver.openOutputStream(uri, "wt") ?: error("Document unavailable")).use { it.write(file.bytes) }
                Reply.json(200, mapOf("saved" to true))
            } catch (_: Exception) {
                runCatching { DocumentsContract.deleteDocument(activity.contentResolver, uri) }
                Reply.error(503, "SAVE_FAILED", "Could not write the file. Check the storage and try again.")
            }
            activity.runOnUiThread { finish(reply) }
        }
    }
    /** One private copy per share, readable only through the URI granted to the chosen app; copies expire after an hour. */
    private fun share(file: ExportFiles.Export): Intent {
        val root = File(activity.cacheDir, SharedFileProvider.FOLDER)
        root.listFiles()?.filter { SharedFileProvider.expired(it) }?.forEach { it.deleteRecursively() }
        val id = java.util.UUID.randomUUID().toString(); val folder = File(root, id).apply { check(mkdirs()) }
        File(folder, file.name).writeBytes(file.bytes)
        val uri = Uri.Builder().scheme("content").authority(SharedFileProvider.AUTHORITY).appendPath(id).appendPath(file.name).build()
        val send = Intent(Intent.ACTION_SEND).setType(file.mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(file.name, uri) }
        return Intent.createChooser(send, "Share ${file.name}")
    }

    private fun finish(reply: Reply) { pending = null; val done = complete; complete = null; done?.invoke(reply) }
    fun close() { closed = true; finish(Reply.error(503, "EXPORT_CLOSED", "Export interrupted. Try again.")); worker.shutdown() }
}
