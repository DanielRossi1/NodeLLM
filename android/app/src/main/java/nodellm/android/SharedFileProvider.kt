package nodellm.android

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File

/**
 * Read-only access to files the user chose to share, for the app picked in the share sheet only (not exported; the
 * share intent grants a one-time read of that one URI). Files live in cache/shared/<uuid>/<name> and expire after an hour.
 */
class SharedFileProvider : ContentProvider() {
    override fun onCreate() = true
    private fun file(uri: Uri): File {
        val root = File(requireNotNull(context).cacheDir, FOLDER).canonicalFile
        val segments = uri.pathSegments
        require(segments.size == 2 && java.util.UUID.fromString(segments[0]).toString() == segments[0]) { "Unknown shared file" }
        val target = File(File(root, segments[0]), segments[1]).canonicalFile
        require(target.parentFile?.parentFile == root && target.isFile && !expired(target.parentFile!!)) { "Unknown or expired shared file" }
        return target
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(mode == "r") { "Shared files are read-only" }
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun getType(uri: Uri): String? = runCatching { mime(file(uri).name) }.getOrNull()
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, arguments: Array<out String>?, order: String?): Cursor {
        val target = file(uri); val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply { addRow(columns.map { if (it == OpenableColumns.SIZE) target.length() else if (it == OpenableColumns.DISPLAY_NAME) target.name else null }) }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, arguments: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, arguments: Array<out String>?) = 0

    companion object {
        const val AUTHORITY = "nodellm.android.shared"
        const val FOLDER = "shared"
        private const val LIFETIME_MILLIS = 3_600_000L
        /** A shared copy is served for an hour after it was made, then refused and removed at the next share. */
        fun expired(folder: File) = System.currentTimeMillis() - folder.lastModified() > LIFETIME_MILLIS
        fun mime(name: String) = nodellm.gateway.ExportFiles.TYPES.entries.firstOrNull { name.endsWith("." + it.value) }?.key ?: "application/octet-stream"
    }
}
