package nodellm.android

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import nodellm.gateway.CaptureFolder
import java.io.File

/**
 * The target of a camera capture (EXTRA_OUTPUT): one file made by [CameraCapture] in cache/capture, readable and writable only
 * through a URI granted to the camera app for that one intent. It serves nothing else and is not exported.
 */
class CaptureFileProvider : ContentProvider() {
    override fun onCreate() = true
    private fun file(uri: Uri): File = requireNotNull(folder(requireNotNull(context)).resolve(uri.pathSegments.singleOrNull())) { "Unknown or expired capture" }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(mode in MODES) { "Unsupported capture mode" }
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.parseMode(mode))
    }
    override fun getType(uri: Uri): String? = if (runCatching { file(uri) }.isSuccess) "image/jpeg" else null
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, arguments: Array<out String>?, order: String?): Cursor {
        val target = file(uri); val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply { addRow(columns.map { if (it == OpenableColumns.SIZE) target.length() else if (it == OpenableColumns.DISPLAY_NAME) DISPLAY_NAME else null }) }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, arguments: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, arguments: Array<out String>?) = 0

    companion object {
        const val AUTHORITY = "nodellm.android.capture"
        const val DISPLAY_NAME = "camera-photo.jpg"
        private val MODES = setOf("r", "w", "rw", "wt", "rwt")
        fun folder(context: android.content.Context) = CaptureFolder(File(context.cacheDir, "capture"))
        fun uri(file: File): Uri = Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(file.name).build()
    }
}
