package nodellm.android

import android.app.Activity
import android.content.Intent
import android.provider.DocumentsContract
import java.util.concurrent.Executor

/** ACTION_CREATE_DOCUMENT has already created the file when the user confirms the picker. With nothing left to write
 *  (the Activity was recreated while the picker was open, so the bytes were lost) the empty file is removed, best effort. */
internal object CreatedDocuments {
    fun discard(activity: Activity, worker: Executor, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (result != Activity.RESULT_OK) return
        runCatching { worker.execute { runCatching { DocumentsContract.deleteDocument(activity.contentResolver, uri) } } }
    }
}
